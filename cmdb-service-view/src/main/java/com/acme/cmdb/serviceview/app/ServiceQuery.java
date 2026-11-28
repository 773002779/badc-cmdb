package com.acme.cmdb.serviceview.app;

/** Filters of {@code GET /api/v1/services}. */
public record ServiceQuery(String q, String env, boolean incompleteOnly) {

    public ServiceQuery {
        q = q == null || q.isBlank() ? null : q.trim();
        env = env == null || env.isBlank() ? null : env.trim();
    }
}
