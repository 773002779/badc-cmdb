package com.acme.cmdb.quality.app;

import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import com.fasterxml.jackson.databind.annotation.JsonNaming;

import java.util.List;

/** Result of a sampling run. */
@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
public record SampleGenerateResult(String period, int perType, int generated,
                                   List<String> types) {

    public SampleGenerateResult {
        types = types == null ? List.of() : List.copyOf(types);
    }
}