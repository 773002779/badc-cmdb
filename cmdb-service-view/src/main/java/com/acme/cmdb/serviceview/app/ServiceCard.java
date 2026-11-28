package com.acme.cmdb.serviceview.app;

import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import com.fasterxml.jackson.databind.annotation.JsonNaming;

import java.util.List;
import java.util.UUID;

/** Service-catalogue card: identity, ownership and completeness. */
@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
public record ServiceCard(
        UUID id,
        String code,
        String name,
        String status,
        String env,
        String owner,
        String slaLevel,
        String systemName,
        int completeness,
        List<CompletenessGap> gaps,
        int resourceCount,
        int dependencyCount) {

    public ServiceCard {
        gaps = gaps == null ? List.of() : List.copyOf(gaps);
    }
}
