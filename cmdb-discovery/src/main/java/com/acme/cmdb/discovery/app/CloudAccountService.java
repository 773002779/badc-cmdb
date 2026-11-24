package com.acme.cmdb.discovery.app;

import com.acme.cmdb.common.audit.Audited;
import com.acme.cmdb.common.error.CmdbException;
import com.acme.cmdb.common.error.ErrorCode;
import com.acme.cmdb.discovery.domain.CloudAccount;
import com.acme.cmdb.discovery.domain.CollectTask;
import com.acme.cmdb.discovery.infra.CloudAccountMapper;
import com.acme.cmdb.discovery.infra.CollectResourceMapMapper;
import com.acme.cmdb.discovery.infra.CollectTaskMapper;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * Cloud-account configuration workflow.
 *
 * <p>Saving requires a test token issued by {@link #test(CloudAccountCommand)}:
 * the token is bound to provider, account, regions and a hash of the credentials
 * and expires after {@code cmdb.discovery.test-token-ttl-seconds}. A tampered
 * or stale token fails with {@code CMDB-4120}, so "test passed then save" is
 * enforced by the server, not only by the SPA.</p>
 */
@Service
public class CloudAccountService {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final TypeReference<Map<String, String>> CREDENTIALS = new TypeReference<>() {
    };

    private final CloudAccountMapper accountMapper;
    private final CollectTaskMapper taskMapper;
    private final CollectResourceMapMapper resourceMapMapper;
    private final CredentialCipher cipher;
    private final CredentialProbe probe;
    private final ConnectionTestTokenService tokens;
    private final ProviderCatalog catalog;

    public CloudAccountService(CloudAccountMapper accountMapper, CollectTaskMapper taskMapper,
                               CollectResourceMapMapper resourceMapMapper,
                               CredentialCipher cipher, CredentialProbe probe,
                               ConnectionTestTokenService tokens, ProviderCatalog catalog) {
        this.accountMapper = accountMapper;
        this.taskMapper = taskMapper;
        this.resourceMapMapper = resourceMapMapper;
        this.cipher = cipher;
        this.probe = probe;
        this.tokens = tokens;
        this.catalog = catalog;
    }

    @Transactional(readOnly = true)
    public List<CloudAccountSummary> list() {
        return accountMapper.findAll().stream().map(account -> new CloudAccountSummary(
                account.id(), account.provider(), account.accountId(), account.alias(),
                account.regions(), account.status(), account.lastCheckAt(),
                account.lastCheckResult(), account.createdAt(),
                taskMapper.countByAccount(account.id()))).toList();
    }

    public ConnectionTestResult test(CloudAccountCommand command) {
        validate(command);
        CredentialProbe.ProbeResult probeResult = probe.probe(command.provider(),
                command.accountId(), command.regions(), command.credentials());
        String token = probeResult.ok() ? tokens.issue(fingerprint(command)) : null;
        return new ConnectionTestResult(probeResult.ok(), probeResult.live(),
                probeResult.message(), probeResult.checks(), token, probeResult.details());
    }

    @Transactional
    @Audited(action = "cloud_account.create", objectType = "cloud_account")
    public long create(CloudAccountCommand command) {
        validate(command);
        requirePassedTest(command);
        String cipherText;
        try {
            cipherText = cipher.encrypt(JSON.writeValueAsString(command.credentials()));
        } catch (Exception e) {
            throw new IllegalStateException("Cannot serialize credentials", e);
        }
        long id;
        try {
            id = accountMapper.insert(new CloudAccount(0, command.provider(),
                    command.accountId(), blankToDefault(command.alias(), command.accountId()),
                    cipherText, null, command.regions(), CloudAccount.STATUS_ACTIVE, null, null));
        } catch (DuplicateKeyException e) {
            throw new CmdbException(ErrorCode.DUPLICATE,
                    "该云账号已存在: " + command.provider() + "/" + command.accountId());
        }
        taskMapper.insert(new CollectTask(0, id,
                "k8s".equalsIgnoreCase(command.provider()) ? "cluster" : "all",
                CollectTask.MODE_FULL, null, true, defaultConfig(command), null, Instant.now(),
                null));
        Map<String, Object> check = new LinkedHashMap<>();
        check.put("ok", true);
        check.put("live", false);
        check.put("message", "凭证已通过保存前连接测试");
        accountMapper.updateCheck(id, Instant.now(), check);
        return id;
    }

    @Transactional
    @Audited(action = "cloud_account.update", objectType = "cloud_account", idParam = 0)
    public void update(long id, CloudAccountCommand command) {
        CloudAccount existing = requireAccount(id);
        if (!existing.provider().equalsIgnoreCase(command.provider())
                || !existing.accountId().equals(command.accountId())) {
            throw new CmdbException(ErrorCode.INVALID_REQUEST,
                    "云厂商与账号 ID 不允许修改");
        }
        validate(command);
        requirePassedTest(command);
        String cipherText;
        try {
            cipherText = cipher.encrypt(JSON.writeValueAsString(command.credentials()));
        } catch (Exception e) {
            throw new IllegalStateException("Cannot serialize credentials", e);
        }
        accountMapper.update(id, blankToDefault(command.alias(), command.accountId()), cipherText,
                null, command.regions(), existing.status());
    }

    @Transactional
    @Audited(action = "cloud_account.delete", objectType = "cloud_account", idParam = 0)
    public void delete(long id) {
        requireAccount(id);
        taskMapper.findByAccount(id).forEach(task -> taskMapper.delete(task.id()));
        resourceMapMapper.deleteByAccount(id);
        accountMapper.delete(id);
    }

    public ConnectionTestResult retest(long id) {
        CloudAccount account = requireAccount(id);
        Map<String, String> credentials = readCredentials(account.credentialCipher());
        CredentialProbe.ProbeResult probeResult = probe.probe(account.provider(),
                account.accountId(), account.regions(), credentials);
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("ok", probeResult.ok());
        result.put("live", probeResult.live());
        result.put("message", probeResult.message());
        result.put("checks", probeResult.checks());
        result.putAll(probeResult.details());
        accountMapper.updateCheck(id, Instant.now(), result);
        CloudAccountCommand command = new CloudAccountCommand(account.provider(),
                account.accountId(), account.alias(), account.regions(), credentials, null);
        return new ConnectionTestResult(probeResult.ok(), probeResult.live(),
                probeResult.message(), probeResult.checks(),
                probeResult.ok() ? tokens.issue(fingerprint(command)) : null,
                probeResult.details());
    }

    public String fingerprint(CloudAccountCommand command) {
        String credentials = command.credentials().entrySet().stream()
                .sorted(Map.Entry.comparingByKey())
                .map(entry -> entry.getKey() + "=" + entry.getValue())
                .collect(Collectors.joining("&"));
        return String.join("|",
                command.provider() == null ? "" : command.provider().toLowerCase(),
                command.accountId() == null ? "" : command.accountId(),
                String.join(",", command.regions()),
                ConnectionTestTokenService.sha256Hex(credentials));
    }

    private void requirePassedTest(CloudAccountCommand command) {
        if (!tokens.verify(command.testToken(), fingerprint(command))) {
            throw new CmdbException(ErrorCode.PRECONDITION_FAILED,
                    "请先测试连接，测试通过后才能保存");
        }
    }

    private void validate(CloudAccountCommand command) {
        ProviderCatalog.ProviderSpec spec = catalog.get(command.provider());
        if (spec == null) {
            throw new CmdbException(ErrorCode.INVALID_REQUEST,
                    "不支持的云厂商: " + command.provider());
        }
        if (command.accountId() == null || command.accountId().isBlank()) {
            throw new CmdbException(ErrorCode.INVALID_REQUEST, "账号 ID 不能为空");
        }
        if (spec.regionRequired() && command.regions().isEmpty()) {
            throw new CmdbException(ErrorCode.INVALID_REQUEST, "至少选择一个区域");
        }
        for (ProviderCatalog.CredentialField field : spec.fields()) {
            if (field.required()) {
                String value = command.credentials().get(field.name());
                if (value == null || value.isBlank()) {
                    throw new CmdbException(ErrorCode.INVALID_REQUEST,
                            field.label() + " 不能为空",
                            Map.of("field", "credentials." + field.name()));
                }
            }
        }
    }

    private CloudAccount requireAccount(long id) {
        return accountMapper.findById(id).orElseThrow(() ->
                new CmdbException(ErrorCode.NOT_FOUND, "云账号不存在: " + id));
    }

    private Map<String, String> readCredentials(String cipherText) {
        try {
            return JSON.readValue(cipher.decrypt(cipherText), CREDENTIALS);
        } catch (Exception e) {
            throw new IllegalStateException("Cannot decrypt stored credentials", e);
        }
    }

    private static Map<String, Object> defaultConfig(CloudAccountCommand command) {
        Map<String, Object> config = new LinkedHashMap<>();
        config.put("region", command.regions().isEmpty() ? "default" : command.regions().get(0));
        config.put("env", "prod");
        config.put("interval_seconds", 1800);
        return config;
    }

    private static String blankToDefault(String value, String fallback) {
        return value == null || value.isBlank() ? fallback : value;
    }
}