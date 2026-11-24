package com.acme.cmdb.discovery.spi;

import java.util.Map;
import java.util.function.Consumer;

/**
 * One connector invocation. {@code cursor} is the persisted cursor before this
 * run (null on the first run); {@code cursorSink} records the next cursor, which
 * {@code CollectService} persists only after a successful run.
 */
public record CollectContext(
        long taskId,
        long accountId,
        String provider,
        String account,
        String region,
        String resourceType,
        String mode,
        String cursor,
        Map<String, Object> config,
        Consumer<String> cursorSink) {

    public CollectContext {
        config = config == null ? Map.of() : Map.copyOf(config);
    }
}