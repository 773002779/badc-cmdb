package com.acme.cmdb.quality.app;

import com.acme.cmdb.quality.domain.QualitySampleView;
import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import com.fasterxml.jackson.databind.annotation.JsonNaming;

import java.util.List;

/** Offset page of accuracy samples. */
@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
public record SamplePage(List<QualitySampleView> items, int total, int limit, int offset) {

    public SamplePage {
        items = items == null ? List.of() : List.copyOf(items);
    }
}