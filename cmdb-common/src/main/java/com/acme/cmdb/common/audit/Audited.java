package com.acme.cmdb.common.audit;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Marks an application method whose invocation must produce an audit entry.
 */
@Target(ElementType.METHOD)
@Retention(RetentionPolicy.RUNTIME)
public @interface Audited {

    /** Stable audit action code, e.g. {@code ci.update}. */
    String action();

    /** Object type written to {@code audit_log.object_type}; defaults to the target class. */
    String objectType() default "";

    /**
     * Index of the method argument that carries the object id, or {@code -1}.
     * When the return value is a number or a record with an {@code id()}
     * accessor, that value wins.
     */
    int idParam() default -1;
}