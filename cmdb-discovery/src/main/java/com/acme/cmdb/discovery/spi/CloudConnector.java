package com.acme.cmdb.discovery.spi;

import java.util.stream.Stream;

/**
 * Collector plugin contract (M1 Task 7). A connector is stateless; everything
 * it needs for one run (account, region, resource type, cursor, config) is in
 * {@link CollectContext}. It must close its own SDK/HTTP resources before the
 * stream is consumed.
 */
public interface CloudConnector {

    /** Provider key used by {@code cloud_account.provider}: huawei/aliyun/tencent/k8s. */
    String provider();

    /**
     * Lists one page (or all pages) of resources. When the connector has a next
     * cursor it must publish it through {@link CollectContext#cursorSink()};
     * the framework persists it only after the run succeeds.
     */
    Stream<RawResource> list(CollectContext ctx);
}