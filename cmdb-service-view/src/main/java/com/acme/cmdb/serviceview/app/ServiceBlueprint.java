package com.acme.cmdb.serviceview.app;

import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import com.fasterxml.jackson.databind.annotation.JsonNaming;

import java.util.List;
import java.util.UUID;

/**
 * Layered service blueprint: business line / system / module / application on
 * top, runtime resources and dependencies below, plus the completeness gaps.
 */
@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
public record ServiceBlueprint(
        UUID id,
        String code,
        String name,
        String env,
        String status,
        String owner,
        String slaLevel,
        int completeness,
        List<CompletenessGap> gaps,
        List<BlueprintNode> lines,
        List<BlueprintNode> systems,
        List<BlueprintNode> modules,
        List<BlueprintNode> applications,
        List<BlueprintNode> resources,
        List<BlueprintNode> dependencies,
        List<BlueprintNode> callers) {

    public ServiceBlueprint {
        gaps = immutable(gaps);
        lines = immutable(lines);
        systems = immutable(systems);
        modules = immutable(modules);
        applications = immutable(applications);
        resources = immutable(resources);
        dependencies = immutable(dependencies);
        callers = immutable(callers);
    }

    private static <T> List<T> immutable(List<T> values) {
        return values == null ? List.of() : List.copyOf(values);
    }
}
