package com.acme.cmdb.discovery.app;

import com.acme.cmdb.common.error.CmdbException;
import com.acme.cmdb.common.error.ErrorCode;
import com.acme.cmdb.core.app.CiDetail;
import com.acme.cmdb.core.app.CiQueryService;
import com.acme.cmdb.core.app.CiWriteCommand;
import com.acme.cmdb.core.app.CiWriteResult;
import com.acme.cmdb.core.app.CiWriteService;
import com.acme.cmdb.core.app.CreateRelationCmd;
import com.acme.cmdb.core.app.RelationService;
import com.acme.cmdb.core.app.UniqueKeyBuilder;
import com.acme.cmdb.discovery.domain.CloudAccount;
import com.acme.cmdb.discovery.domain.CollectResourceMap;
import com.acme.cmdb.discovery.domain.CollectRun;
import com.acme.cmdb.discovery.domain.CollectTask;
import com.acme.cmdb.discovery.infra.CloudAccountMapper;
import com.acme.cmdb.discovery.infra.CollectCursorMapper;
import com.acme.cmdb.discovery.infra.CollectResourceMapMapper;
import com.acme.cmdb.discovery.infra.CollectRunMapper;
import com.acme.cmdb.discovery.infra.CollectTaskMapper;
import com.acme.cmdb.discovery.spi.CloudConnector;
import com.acme.cmdb.discovery.spi.CollectContext;
import com.acme.cmdb.discovery.spi.RawRelation;
import com.acme.cmdb.discovery.spi.RawResource;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import java.util.stream.Collectors;

/**
 * Runs one collection task (M1 Task 7).
 *
 * <p>Flow: load account/connector → retry the connector (default 3 attempts)
 * → normalize every resource through the single CI write path (source
 * {@code cloud_api}) → project candidate relations → advance the cursor only
 * after success → increment the miss counter of resources that disappeared and
 * mark a CI {@code offline} after three consecutive misses.</p>
 *
 * <p>A connector failure after all retries marks the run {@code failed} and
 * raises {@code CMDB-5031}; a per-resource write failure is counted in
 * {@code failed} and turns the run {@code partial} without aborting the batch.</p>
 */
@Service
public class CollectService {

    private static final System.Logger LOG = System.getLogger(CollectService.class.getName());

    public static final int MISS_ROUNDS = 3;
    public static final int DEFAULT_INTERVAL_SECONDS = 1800;
    public static final int DEFAULT_RETRY_ATTEMPTS = 3;

    private static final String SOURCE = "cloud_api";
    private static final String COLLECTOR = "collector";

    private final CloudAccountMapper accountMapper;
    private final CollectTaskMapper taskMapper;
    private final CollectRunMapper runMapper;
    private final CollectCursorMapper cursorMapper;
    private final CollectResourceMapMapper resourceMapMapper;
    private final CiWriteService ciWriteService;
    private final CiQueryService ciQueryService;
    private final RelationService relationService;
    private final UniqueKeyBuilder uniqueKeyBuilder;
    private final CloudCredentialReader credentialReader;
    private final Map<String, CloudConnector> connectors;

    public CollectService(CloudAccountMapper accountMapper, CollectTaskMapper taskMapper,
                          CollectRunMapper runMapper, CollectCursorMapper cursorMapper,
                          CollectResourceMapMapper resourceMapMapper, CiWriteService ciWriteService,
                          CiQueryService ciQueryService, RelationService relationService,
                          UniqueKeyBuilder uniqueKeyBuilder,
                          CloudCredentialReader credentialReader,
                          List<CloudConnector> connectors) {
        this.accountMapper = accountMapper;
        this.taskMapper = taskMapper;
        this.runMapper = runMapper;
        this.cursorMapper = cursorMapper;
        this.resourceMapMapper = resourceMapMapper;
        this.ciWriteService = ciWriteService;
        this.ciQueryService = ciQueryService;
        this.relationService = relationService;
        this.uniqueKeyBuilder = uniqueKeyBuilder;
        this.credentialReader = credentialReader;
        this.connectors = connectors.stream().collect(Collectors.toMap(
                CloudConnector::provider, connector -> connector, (left, right) -> {
                    throw new IllegalStateException("Duplicate connector for provider "
                            + left.provider());
                }, LinkedHashMap::new));
    }

    public CollectStats run(long taskId) {
        return run(taskId, "schedule");
    }

    public CollectStats run(long taskId, String triggerType) {
        CollectTask task = taskMapper.findById(taskId).orElseThrow(() ->
                new CmdbException(ErrorCode.NOT_FOUND, "Collect task not found: " + taskId));
        CloudAccount account = accountMapper.findById(task.accountId()).orElseThrow(() ->
                new CmdbException(ErrorCode.NOT_FOUND,
                        "Cloud account not found: " + task.accountId()));
        CloudConnector connector = connectors.get(account.provider());
        if (connector == null) {
            throw new CmdbException(ErrorCode.CLOUD_UNAVAILABLE,
                    "No connector registered for provider " + account.provider());
        }

        String region = task.region(account.regions().isEmpty() ? "default"
                : account.regions().get(0));
        String cursor = cursorMapper.find(task.id(), region, task.resourceType()).orElse(null);
        Instant startedAt = Instant.now();
        long runId = runMapper.start(task.id(), triggerType, startedAt);

        try {
            Collected collected = collectWithRetry(connector, task, account, region, cursor);
            Counts counts = writeResources(collected.resources(), task, account, region, runId);
            if (collected.nextCursor() != null && !collected.nextCursor().equals(cursor)) {
                cursorMapper.upsert(task.id(), region, task.resourceType(), collected.nextCursor());
            }
            int missing = markMissing(account, task, region, counts.seenResourceIds(), runId);
            String status = counts.failed() == 0 ? CollectRun.SUCCESS : CollectRun.PARTIAL;
            CollectStats stats = new CollectStats(runId, status, counts.created(),
                    counts.updated(), counts.unchanged(), counts.failed(), missing,
                    counts.relations());
            runMapper.finish(runId, status, stats.toMap(), null, Instant.now());
            taskMapper.updateAfterRun(task.id(), Instant.now(), Instant.now().plusSeconds(
                    task.intervalSeconds(DEFAULT_INTERVAL_SECONDS)));
            return stats;
        } catch (RuntimeException e) {
            runMapper.finish(runId, CollectRun.FAILED, Map.of(), e.getMessage(), Instant.now());
            throw e;
        }
    }

    // ------------------------------------------------------------------
    // Connector invocation and retry
    // ------------------------------------------------------------------

    private Collected collectWithRetry(CloudConnector connector, CollectTask task,
                                       CloudAccount account, String region, String cursor) {
        int attempts = intConfig(task.config(), "retry_attempts", DEFAULT_RETRY_ATTEMPTS);
        long delayMillis = longConfig(task.config(), "retry_delay_ms", 0);
        Map<String, String> credentials;
        try {
            credentials = credentialReader.read(account);
        } catch (RuntimeException e) {
            throw new CmdbException(ErrorCode.CLOUD_UNAVAILABLE,
                    "Cannot decrypt credentials of account " + account.id(), null, e);
        }
        RuntimeException last = null;
        for (int attempt = 1; attempt <= attempts; attempt++) {
            AtomicReference<String> nextCursor = new AtomicReference<>(cursor);
            try {
                CollectContext ctx = new CollectContext(task.id(), account.id(),
                        account.provider(), account.accountId(), region, task.resourceType(),
                        task.mode(), cursor, task.config(), nextCursor::set, credentials);
                List<RawResource> resources = connector.list(ctx)
                        .filter(Objects::nonNull)
                        .toList();
                return new Collected(resources, nextCursor.get());
            } catch (RuntimeException e) {
                last = e;
                if (attempt < attempts && delayMillis > 0) {
                    sleep(delayMillis);
                }
            }
        }
        throw new CmdbException(ErrorCode.CLOUD_UNAVAILABLE,
                "Collector " + account.provider() + " failed after " + attempts + " attempts",
                Map.of("taskId", task.id(), "attempts", attempts), last);
    }

    // ------------------------------------------------------------------
    // Writes, relations, missing detection
    // ------------------------------------------------------------------

    private Counts writeResources(List<RawResource> resources, CollectTask task,
                                  CloudAccount account, String region, long runId) {
        int created = 0;
        int updated = 0;
        int unchanged = 0;
        int failed = 0;
        int relations = 0;
        Set<String> seen = new java.util.LinkedHashSet<>();
        Map<String, UUID> ciByKey = new HashMap<>();
        String requestId = requestId(runId);
        String env = stringConfig(task.config(), "env");

        for (RawResource resource : resources) {
            String resourceRegion = resource.region() == null || resource.region().isBlank()
                    ? region : resource.region();
            seen.add(resource.resourceId());
            String uniqueKey;
            try {
                uniqueKey = uniqueKeyBuilder.buildUniqueKey(account.provider(),
                        account.accountId(), resourceRegion, resource.resourceType(),
                        resource.resourceId());
            } catch (RuntimeException e) {
                failed++;
                continue;
            }

            UUID ciId;
            try {
                CiWriteResult result = ciWriteService.write(new CiWriteCommand(SOURCE,
                        resource.resourceType(), uniqueKey,
                        resource.name() == null ? resource.resourceId() : resource.name(),
                        resource.attrs(), resource.tags(), COLLECTOR, List.of(), null, null,
                        env, null, null, requestId));
                ciId = result.ciId();
                if (result.created()) {
                    created++;
                } else if (!result.changes().isEmpty()) {
                    updated++;
                } else {
                    unchanged++;
                }
            } catch (RuntimeException e) {
                failed++;
                LOG.log(System.Logger.Level.WARNING, "CI write failed for "
                        + resource.resourceType() + "/" + resource.resourceId(), e);
                continue;
            }

            ciByKey.put(uniqueKey, ciId);
            // The mapping scope is the task's resource type, so a connector that
            // returns several unified types in one run (Huawei/K8s) still has one
            // deterministic "not seen this round" set.
            resourceMapMapper.upsertSeen(account.id(), resourceRegion, task.resourceType(),
                    resource.resourceId(), ciId, Instant.now());
        }

        for (RawResource resource : resources) {
            String resourceRegion = resource.region() == null || resource.region().isBlank()
                    ? region : resource.region();
            for (RawRelation relation : resource.relations()) {
                String srcKey = uniqueKeyBuilder.buildUniqueKey(account.provider(),
                        account.accountId(), resourceRegion, relation.srcResourceType(),
                        relation.srcResourceId());
                String dstKey = uniqueKeyBuilder.buildUniqueKey(account.provider(),
                        account.accountId(), resourceRegion, relation.dstResourceType(),
                        relation.dstResourceId());
                UUID src = ciByKey.get(srcKey);
                UUID dst = ciByKey.get(dstKey);
                if (src == null || dst == null) {
                    continue;
                }
                try {
                    relationService.create(new CreateRelationCmd(relation.typeCode(), src, dst,
                            SOURCE, new BigDecimal("0.99"), relation.props(), COLLECTOR,
                            requestId));
                    relations++;
                } catch (CmdbException e) {
                    // CMDB-4091: the same relation was already discovered (idempotent rerun).
                    if (!ErrorCode.DUPLICATE.code().equals(e.code())) {
                        failed++;
                    }
                }
            }
        }
        return new Counts(created, updated, unchanged, failed, relations, seen);
    }

    private int markMissing(CloudAccount account, CollectTask task, String region,
                            Set<String> seen, long runId) {
        List<CollectResourceMap> mapped = resourceMapMapper.findPresentByScope(account.id(),
                region, task.resourceType());
        int missing = 0;
        for (CollectResourceMap row : mapped) {
            if (seen.contains(row.resourceId())) {
                continue;
            }
            int missCount = resourceMapMapper.incrementMiss(row.id());
            if (missCount < MISS_ROUNDS) {
                continue;
            }
            resourceMapMapper.markMissing(row.id());
            if (markCiOffline(row.ciId(), requestId(runId))) {
                missing++;
            }
        }
        return missing;
    }

    private boolean markCiOffline(UUID ciId, String requestId) {
        try {
            CiDetail detail = ciQueryService.get(ciId);
            CiWriteResult result = ciWriteService.write(new CiWriteCommand(SOURCE,
                    detail.typeCode(), detail.uniqueKey(), null, Map.of(), Map.of(), COLLECTOR,
                    List.of(), null, "offline", null, null, null, requestId));
            return !result.changes().isEmpty();
        } catch (RuntimeException e) {
            // The CI was deleted concurrently; the mapping row stays missing.
            return false;
        }
    }

    // ------------------------------------------------------------------
    // Helpers
    // ------------------------------------------------------------------

    private static String requestId(long runId) {
        return "collect-run-" + runId;
    }

    private static int intConfig(Map<String, Object> config, String key, int fallback) {
        Object value = config.get(key);
        return value instanceof Number number ? number.intValue() : fallback;
    }

    private static long longConfig(Map<String, Object> config, String key, long fallback) {
        Object value = config.get(key);
        return value instanceof Number number ? number.longValue() : fallback;
    }

    private static String stringConfig(Map<String, Object> config, String key) {
        Object value = config.get(key);
        return value == null || value.toString().isBlank() ? null : value.toString();
    }

    private static void sleep(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private record Collected(List<RawResource> resources, String nextCursor) {
    }

    private record Counts(int created, int updated, int unchanged, int failed, int relations,
                          Set<String> seenResourceIds) {
    }
}