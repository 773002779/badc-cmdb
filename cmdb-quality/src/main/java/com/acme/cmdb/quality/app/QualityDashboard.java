package com.acme.cmdb.quality.app;

import com.acme.cmdb.quality.infra.QualityIssueMapper;
import com.acme.cmdb.quality.infra.QualityRunMapper;
import com.acme.cmdb.quality.infra.QualitySnapshotMapper;
import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import com.fasterxml.jackson.databind.annotation.JsonNaming;

import java.util.List;
import java.util.Map;

/** One quality board payload. */
@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
public record QualityDashboard(
        int averageScore,
        int totalCis,
        int scoredCis,
        double coverage,
        double timeliness,
        int openIssues,
        Map<String, Integer> openByLevel,
        Map<String, Integer> openByDimension,
        double closureRate,
        List<QualityIssueMapper.RuleCount> topRules,
        List<QualitySnapshotMapper.TrendPoint> trend,
        List<QualityRunMapper.RunView> recentRuns) {

    public QualityDashboard {
        openByLevel = openByLevel == null ? Map.of() : Map.copyOf(openByLevel);
        openByDimension = openByDimension == null ? Map.of() : Map.copyOf(openByDimension);
        topRules = topRules == null ? List.of() : List.copyOf(topRules);
        trend = trend == null ? List.of() : List.copyOf(trend);
        recentRuns = recentRuns == null ? List.of() : List.copyOf(recentRuns);
    }
}
