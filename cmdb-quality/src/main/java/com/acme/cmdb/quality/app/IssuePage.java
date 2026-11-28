package com.acme.cmdb.quality.app;

import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import com.fasterxml.jackson.databind.annotation.JsonNaming;

import java.util.List;

/** Cursor-less page of issues (offset pagination is enough for the M2 board). */
@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
public record IssuePage(List<com.acme.cmdb.quality.domain.QualityIssueView> items,
                        int total, int limit, int offset) {

    public IssuePage {
        items = items == null ? List.of() : List.copyOf(items);
    }
}
