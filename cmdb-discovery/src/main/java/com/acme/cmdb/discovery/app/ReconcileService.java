package com.acme.cmdb.discovery.app;

import com.acme.cmdb.common.error.CmdbException;
import com.acme.cmdb.common.error.ErrorCode;
import com.acme.cmdb.common.governance.DiscrepancySink;
import com.acme.cmdb.discovery.domain.CloudAccount;
import com.acme.cmdb.discovery.domain.CollectResourceMap;
import com.acme.cmdb.discovery.domain.CollectTask;
import com.acme.cmdb.discovery.infra.CloudAccountMapper;
import com.acme.cmdb.discovery.infra.CollectResourceMapMapper;
import com.acme.cmdb.discovery.infra.CollectTaskMapper;
import com.acme.cmdb.discovery.spi.CloudConnector;
import com.acme.cmdb.discovery.spi.CollectContext;
import com.acme.cmdb.discovery.spi.RawResource;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Daily reconciliation (FR-DIS-13): compares the cloud inventory with the
 * {@code collect_resource_map} of one account/region. The report separates
 * "missing in CMDB" (cloud has it, we do not) from "extra in CMDB" (we still
 * manage it, the cloud no longer returns it).
 *
 * <p>Differences are also handed to the optional {@link DiscrepancySink}
 * ({@code cmdb-quality} turns them into governance tasks). The sink is capped
 * per run so a large drift cannot flood the task queue; the report itself
 * always carries the full counts.</p>
 */
@Service
public class ReconcileService {

    private static final Logger log = LoggerFactory.getLogger(ReconcileService.class);
    private static final int MAX_TASKS_PER_RUN = 200;

    private final CloudAccountMapper accountMapper;
    private final CollectTaskMapper taskMapper;
    private final CollectResourceMapMapper resourceMapMapper;
    private final CloudCredentialReader credentialReader;
    private final Map<String, CloudConnector> connectors;
    private final ObjectProvider<DiscrepancySink> discrepancySink;

    public ReconcileService(CloudAccountMapper accountMapper, CollectTaskMapper taskMapper,
                            CollectResourceMapMapper resourceMapMapper,
                            CloudCredentialReader credentialReader,
                            List<CloudConnector> connectors,
                            ObjectProvider<DiscrepancySink> discrepancySink) {
        this.accountMapper = accountMapper;
        this.taskMapper = taskMapper;
        this.resourceMapMapper = resourceMapMapper;
        this.credentialReader = credentialReader;
        this.connectors = connectors.stream().collect(Collectors.toMap(
                CloudConnector::provider, connector -> connector, (left, right) -> left,
                LinkedHashMap::new));
        this.discrepancySink = discrepancySink;
    }

    public ReconcileReport reconcile(long accountId, String region) {
        CloudAccount account = accountMapper.findById(accountId).orElseThrow(() ->
                new CmdbException(ErrorCode.NOT_FOUND, "Cloud account not found: " + accountId));
        CloudConnector connector = connectors.get(account.provider());
        if (connector == null) {
            throw new CmdbException(ErrorCode.CLOUD_UNAVAILABLE,
                    "No connector registered for provider " + account.provider());
        }
        String scopeRegion = region == null || region.isBlank()
                ? (account.regions().isEmpty() ? "default" : account.regions().get(0))
                : region;
        Map<String, String> credentials = credentialReader.read(account);

        List<ReconcileReport.TypeReport> types = new ArrayList<>();
        int cloudTotal = 0;
        int managedTotal = 0;
        int missingTotal = 0;
        int extraTotal = 0;
        int sinkBudget = MAX_TASKS_PER_RUN;

        for (CollectTask task : taskMapper.findByAccount(accountId)) {
            if (!scopeRegion.equals(task.region(scopeRegion))) {
                continue;
            }
            Set<String> cloudIds;
            try {
                CollectContext ctx = new CollectContext(task.id(), account.id(),
                        account.provider(), account.accountId(), scopeRegion, task.resourceType(),
                        task.mode(), null, task.config(), ignored -> {
                }, credentials);
                cloudIds = connector.list(ctx).map(RawResource::resourceId)
                        .collect(Collectors.toCollection(LinkedHashSet::new));
            } catch (RuntimeException e) {
                throw new CmdbException(ErrorCode.CLOUD_UNAVAILABLE,
                        "Reconcile failed for " + task.resourceType(), null, e);
            }
            List<CollectResourceMap> managed = resourceMapMapper.findPresentByScope(account.id(),
                    scopeRegion, task.resourceType());
            Set<String> managedIds = managed.stream().map(CollectResourceMap::resourceId)
                    .collect(Collectors.toCollection(LinkedHashSet::new));

            int missing = (int) cloudIds.stream().filter(id -> !managedIds.contains(id)).count();
            int extra = (int) managedIds.stream().filter(id -> !cloudIds.contains(id)).count();
            types.add(new ReconcileReport.TypeReport(task.resourceType(), cloudIds.size(),
                    managedIds.size(), missing, extra));
            sinkBudget -= reportDiscrepancies(account.id(), scopeRegion, task.resourceType(),
                    cloudIds, managedIds, sinkBudget);
            cloudTotal += cloudIds.size();
            managedTotal += managedIds.size();
            missingTotal += missing;
            extraTotal += extra;
        }

        return new ReconcileReport(accountId, scopeRegion, types, cloudTotal, managedTotal,
                missingTotal, extraTotal);
    }

    /** @return how many discrepancies were handed to the sink */
    private int reportDiscrepancies(long accountId, String region, String resourceType,
                                    Set<String> cloudIds, Set<String> managedIds, int budget) {
        if (budget <= 0) {
            return 0;
        }
        DiscrepancySink sink = discrepancySink.getIfAvailable();
        if (sink == null) {
            return 0;
        }
        int reported = 0;
        try {
            for (String id : cloudIds) {
                if (reported >= budget) {
                    return reported;
                }
                if (!managedIds.contains(id)) {
                    sink.reconcileDiscrepancy(accountId, region, resourceType, id, true);
                    reported++;
                }
            }
            for (String id : managedIds) {
                if (reported >= budget) {
                    return reported;
                }
                if (!cloudIds.contains(id)) {
                    sink.reconcileDiscrepancy(accountId, region, resourceType, id, false);
                    reported++;
                }
            }
        } catch (RuntimeException e) {
            // A governance failure must never fail the reconciliation report.
            log.warn("Could not record reconcile discrepancy for {}: {}", resourceType,
                    e.getMessage());
        }
        return reported;
    }
}