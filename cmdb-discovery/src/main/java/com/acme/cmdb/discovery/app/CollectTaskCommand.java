package com.acme.cmdb.discovery.app;

import com.acme.cmdb.discovery.domain.CollectTask;

import java.time.Instant;
import java.util.Map;

/** Input of collect-task create/update. */
public record CollectTaskCommand(
        long accountId,
        String resourceType,
        String mode,
        String cronExpr,
        Boolean enabled,
        Map<String, Object> config) {

    public CollectTaskCommand {
        config = config == null ? Map.of() : Map.copyOf(config);
    }

    public CollectTask toTask() {
        return new CollectTask(0, accountId,
                resourceType == null || resourceType.isBlank() ? "all" : resourceType,
                mode == null || mode.isBlank() ? CollectTask.MODE_FULL : mode,
                cronExpr, enabled == null || enabled, config, null, Instant.now(), null);
    }
}