package com.acme.cmdb.api.dto;

import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import com.fasterxml.jackson.databind.annotation.JsonNaming;

import java.math.BigDecimal;
import java.time.Instant;

/** One recorded observation of a conflicted attribute. */
@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
public record CandidateView(String source, Object value, BigDecimal confidence, Instant at) {
}