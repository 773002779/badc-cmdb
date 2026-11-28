package com.acme.cmdb.serviceview.app;

import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import com.fasterxml.jackson.databind.annotation.JsonNaming;

/** One missing (or weak) input of the service completeness score. */
@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
public record CompletenessGap(String code, String label, int weight) {
}
