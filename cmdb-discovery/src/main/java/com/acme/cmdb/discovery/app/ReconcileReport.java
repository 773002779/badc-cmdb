package com.acme.cmdb.discovery.app;

import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import com.fasterxml.jackson.databind.annotation.JsonNaming;

import java.util.List;

/**
 * Daily reconciliation report (FR-DIS-13): cloud inventory vs the resources the
 * CMDB manages. {@code missingInCmdb} are cloud resources not managed yet;
 * {@code extraInCmdb} are rows the cloud no longer returns.
 */
@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
public record ReconcileReport(
        long accountId,
        String region,
        List<TypeReport> types,
        int cloud,
        int managed,
        int missingInCmdb,
        int extraInCmdb) {

    public ReconcileReport {
        types = types == null ? List.of() : List.copyOf(types);
    }

    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    public record TypeReport(
            String resourceType,
            int cloud,
            int managed,
            int missingInCmdb,
            int extraInCmdb) {
    }
}