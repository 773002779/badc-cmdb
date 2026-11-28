package com.acme.cmdb.core.app;

/** Aggregate quality inputs of the live CI population. */
public record CiQualityStats(int total, int scored, double averageScore, int freshWithin7Days) {
}
