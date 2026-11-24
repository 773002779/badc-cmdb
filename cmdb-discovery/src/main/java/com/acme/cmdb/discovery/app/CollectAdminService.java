package com.acme.cmdb.discovery.app;

import com.acme.cmdb.common.error.CmdbException;
import com.acme.cmdb.common.error.ErrorCode;
import com.acme.cmdb.discovery.domain.CloudAccount;
import com.acme.cmdb.discovery.domain.CollectRun;
import com.acme.cmdb.discovery.domain.CollectTask;
import com.acme.cmdb.discovery.infra.CloudAccountMapper;
import com.acme.cmdb.discovery.infra.CollectRunMapper;
import com.acme.cmdb.discovery.infra.CollectTaskMapper;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * CRUD and run-history facade for the collection administrator UI. The actual
 * execution stays in {@link CollectService}, so a manual run is identical to a
 * scheduled one (same retries, cursor and missing detection).
 */
@Service
public class CollectAdminService {

    private final CollectTaskMapper taskMapper;
    private final CollectRunMapper runMapper;
    private final CloudAccountMapper accountMapper;
    private final CollectService collectService;

    public CollectAdminService(CollectTaskMapper taskMapper, CollectRunMapper runMapper,
                               CloudAccountMapper accountMapper, CollectService collectService) {
        this.taskMapper = taskMapper;
        this.runMapper = runMapper;
        this.accountMapper = accountMapper;
        this.collectService = collectService;
    }

    @Transactional(readOnly = true)
    public List<CollectTaskSummary> listTasks() {
        List<CollectTask> tasks = taskMapper.findAll();
        Map<Long, CloudAccount> accounts = accounts(tasks);
        return tasks.stream().map(task -> {
            CloudAccount account = accounts.get(task.accountId());
            Optional<CollectRun> last = runMapper.findByTask(task.id(), 1).stream().findFirst();
            return CollectTaskSummary.of(task,
                    account == null ? null : account.provider(),
                    account == null ? null : account.accountId(),
                    account == null ? null : account.alias(),
                    last.map(CollectRun::status).orElse(null),
                    last.map(CollectRun::stats).orElse(Map.of()));
        }).toList();
    }

    @Transactional
    public long create(CollectTaskCommand command) {
        requireAccount(command.accountId());
        return taskMapper.insert(command.toTask());
    }

    @Transactional
    public void update(long id, CollectTaskCommand command) {
        CollectTask existing = taskMapper.findById(id).orElseThrow(() ->
                new CmdbException(ErrorCode.NOT_FOUND, "采集任务不存在: " + id));
        taskMapper.update(id, command.mode() == null ? existing.mode() : command.mode(),
                command.cronExpr(), command.enabled() == null || command.enabled(),
                command.config().isEmpty() ? existing.config() : command.config());
    }

    @Transactional
    public void setEnabled(long id, boolean enabled) {
        taskMapper.findById(id).orElseThrow(() ->
                new CmdbException(ErrorCode.NOT_FOUND, "采集任务不存在: " + id));
        taskMapper.setEnabled(id, enabled);
    }

    @Transactional
    public void delete(long id) {
        taskMapper.findById(id).orElseThrow(() ->
                new CmdbException(ErrorCode.NOT_FOUND, "采集任务不存在: " + id));
        taskMapper.delete(id);
    }

    public CollectStats run(long id, String triggerType) {
        return collectService.run(id, triggerType == null ? "manual" : triggerType);
    }

    @Transactional(readOnly = true)
    public List<CollectRunSummary> runs(long taskId, int limit) {
        CollectTask task = taskMapper.findById(taskId).orElseThrow(() ->
                new CmdbException(ErrorCode.NOT_FOUND, "采集任务不存在: " + taskId));
        CloudAccount account = accountMapper.findById(task.accountId()).orElse(null);
        return runMapper.findByTask(taskId, limit).stream()
                .map(run -> CollectRunSummary.of(run, task.accountId(),
                        account == null ? null : account.provider(),
                        account == null ? null : account.accountId(), task.resourceType()))
                .toList();
    }

    @Transactional(readOnly = true)
    public List<CollectRunSummary> recentRuns(int limit) {
        List<CollectRun> runs = runMapper.findRecent(limit);
        Map<Long, CollectTask> tasks = new HashMap<>();
        Map<Long, CloudAccount> accounts = new HashMap<>();
        return runs.stream().map(run -> {
            CollectTask task = tasks.computeIfAbsent(run.taskId(),
                    id -> taskMapper.findById(id).orElse(null));
            CloudAccount account = task == null ? null : accounts.computeIfAbsent(task.accountId(),
                    id -> accountMapper.findById(id).orElse(null));
            return CollectRunSummary.of(run, task == null ? 0 : task.accountId(),
                    account == null ? null : account.provider(),
                    account == null ? null : account.accountId(),
                    task == null ? null : task.resourceType());
        }).toList();
    }

    private Map<Long, CloudAccount> accounts(List<CollectTask> tasks) {
        Map<Long, CloudAccount> accounts = new HashMap<>();
        for (CollectTask task : tasks) {
            accounts.computeIfAbsent(task.accountId(),
                    id -> accountMapper.findById(id).orElse(null));
        }
        return accounts;
    }

    private void requireAccount(long accountId) {
        if (accountMapper.findById(accountId).isEmpty()) {
            throw new CmdbException(ErrorCode.NOT_FOUND, "云账号不存在: " + accountId);
        }
    }
}