package com.acme.cmdb.discovery.app;

import com.acme.cmdb.discovery.domain.CloudAccount;
import com.acme.cmdb.discovery.infra.CloudAccountMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.util.List;

/**
 * Daily cloud-vs-CMDB reconciliation (FR-DIS-13).
 *
 * <p>Runs once per active account and region, reusing
 * {@link ReconcileService#reconcile(long, String)} — the same code path as the
 * manual endpoint. One account/region failure is logged and does not stop the
 * rest of the sweep. The report itself is read-only; turning findings into
 * governance tasks is M2.</p>
 */
@Component
@EnableScheduling
@ConditionalOnProperty(name = "cmdb.discovery.reconcile.enabled",
        havingValue = "true", matchIfMissing = true)
public class ReconcileScheduler {

    private static final Logger log = LoggerFactory.getLogger(ReconcileScheduler.class);

    private final CloudAccountMapper accountMapper;
    private final ReconcileService reconcileService;

    public ReconcileScheduler(CloudAccountMapper accountMapper,
                              ReconcileService reconcileService) {
        this.accountMapper = accountMapper;
        this.reconcileService = reconcileService;
    }

    @Scheduled(cron = "${cmdb.discovery.reconcile.cron:0 30 2 * * *}")
    public void daily() {
        List<CloudAccount> accounts = accountMapper.findActive();
        if (accounts.isEmpty()) {
            log.debug("Daily reconcile: no active cloud accounts");
            return;
        }
        int succeeded = 0;
        int failed = 0;
        for (CloudAccount account : accounts) {
            List<String> regions = account.regions().isEmpty()
                    ? List.of("default") : account.regions();
            for (String region : regions) {
                try {
                    ReconcileReport report = reconcileService.reconcile(account.id(), region);
                    log.info("Reconcile account={} region={}: cloud={}, managed={}, "
                                    + "missing_in_cmdb={}, extra_in_cmdb={}",
                            account.id(), region, report.cloud(), report.managed(),
                            report.missingInCmdb(), report.extraInCmdb());
                    succeeded++;
                } catch (RuntimeException e) {
                    failed++;
                    log.warn("Reconcile failed for account={} region={}: {}",
                            account.id(), region, e.getMessage());
                }
            }
        }
        log.info("Daily reconcile finished: scopes={}, failed={}", succeeded + failed, failed);
    }
}
