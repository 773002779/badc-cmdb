package com.acme.cmdb.quality.app;

import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import com.fasterxml.jackson.databind.annotation.JsonNaming;

/**
 * Body of {@code PUT /quality/samples/{id}}.
 *
 * <p>The operator reports the value actually observed in the source system;
 * the server compares it with the frozen {@code system_value} and stores the
 * verdict, so accuracy cannot be entered directly.</p>
 */
@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
public record SampleVerifyCommand(Object actualValue, String note) {
}