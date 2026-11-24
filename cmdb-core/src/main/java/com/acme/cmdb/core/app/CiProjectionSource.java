package com.acme.cmdb.core.app;

import java.util.function.Consumer;

/**
 * Streaming source of every live CI, used by the graph rebuild without loading
 * the whole table into memory. Implemented by {@link CiQueryService}.
 */
@FunctionalInterface
public interface CiProjectionSource {

    void forEachCi(Consumer<CiSummary> consumer);
}