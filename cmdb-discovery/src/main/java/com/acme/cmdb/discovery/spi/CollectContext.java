package com.acme.cmdb.discovery.spi;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.Consumer;

/**
 * One connector invocation.
 *
 * <p>{@code cursor} is the persisted cursor before this run (null on the first
 * run); {@code cursorSink} records the next cursor, which {@code CollectService}
 * persists only after a successful run. {@code credentials} is the decrypted
 * account credential map; it is never logged or persisted by a connector.</p>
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
        Consumer<String> cursorSink,
        Map<String, String> credentials) {

    public CollectContext {
        config = config == null ? Map.of() : Map.copyOf(config);
        credentials = credentials == null ? Map.of()
                : Collections.unmodifiableMap(new LinkedHashMap<>(credentials));
    }

    /** Compatibility constructor for fixture-only connectors and tests. */
    public CollectContext(long taskId, long accountId, String provider, String account,
                          String region, String resourceType, String mode, String cursor,
                          Map<String, Object> config, Consumer<String> cursorSink) {
        this(taskId, accountId, provider, account, region, resourceType, mode, cursor, config,
                cursorSink, Map.of());
    }
}