package com.acme.cmdb.serviceview.app;

import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import com.fasterxml.jackson.databind.annotation.JsonNaming;

import java.util.Map;

/** Service detail page: card, raw attributes and optimistic-lock version. */
@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
public record ServiceDetail(
        ServiceCard card,
        Map<String, Object> attrs,
        Map<String, String> tags,
        long version) {

    public ServiceDetail {
        attrs = attrs == null ? Map.of() : Map.copyOf(attrs);
        tags = tags == null ? Map.of() : Map.copyOf(tags);
    }
}
