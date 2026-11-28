package com.acme.cmdb.common.governance;

/**
 * Optional sink for reconciliation discrepancies (FR-DIS-13 -> M2-3).
 *
 * <p>{@code cmdb-discovery} must not depend on the governance/quality module,
 * and the quality module must not depend on discovery. This interface lives in
 * {@code cmdb-common}: discovery reports "the cloud has a resource the CMDB does
 * not manage" (or the reverse), and a governance implementation may turn it
 * into a task. When no implementation is registered the report is still
 * produced and the discrepancy is only logged.</p>
 */
public interface DiscrepancySink {

    /**
     * @param accountId    cloud account id
     * @param region       account region of the reconcile run
     * @param resourceType collector resource type ({@code ecs}, {@code evs}, ...)
     * @param resourceId   provider resource id
     * @param missing      {@code true}: cloud resource not managed by the CMDB;
     *                     {@code false}: managed row the cloud no longer returns
     */
    void reconcileDiscrepancy(long accountId, String region, String resourceType,
                              String resourceId, boolean missing);
}