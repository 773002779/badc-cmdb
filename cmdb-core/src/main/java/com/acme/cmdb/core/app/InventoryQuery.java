package com.acme.cmdb.core.app;

/**
 * Ansible dynamic-inventory query (API design 1.8).
 *
 * @param groupBy         {@code service} (tag service/system), {@code env} or {@code tag}
 * @param tagKey          tag used when {@code groupBy=tag}; defaults to {@code system}
 * @param tagFilter       optional {@code key:value} AND filter applied to hosts
 * @param env             optional environment filter
 * @param includeHostvars when true emit {@code _meta.hostvars}
 * @param limit           host cap; the API rejects a larger result instead of truncating silently
 */
public record InventoryQuery(
        String groupBy,
        String tagKey,
        String tagFilter,
        String env,
        boolean includeHostvars,
        int limit) {

    public static final String GROUP_SERVICE = "service";
    public static final String GROUP_ENV = "env";
    public static final String GROUP_TAG = "tag";
    public static final int DEFAULT_LIMIT = 5_000;
}