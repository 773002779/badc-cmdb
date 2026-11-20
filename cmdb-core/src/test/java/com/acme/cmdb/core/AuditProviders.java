package com.acme.cmdb.core;

import com.acme.cmdb.common.audit.AuditSink;
import org.springframework.beans.factory.ObjectProvider;

/**
 * {@link ObjectProvider} stubs for tests that construct {@code CiWriteService}
 * by hand. {@link #none()} reproduces a context without an {@code AuditSink}
 * bean: the write path must be a no-op, never fail (review C2).
 */
public final class AuditProviders {

    private static final ObjectProvider<AuditSink> NONE = new ObjectProvider<>() {
        @Override
        public AuditSink getObject() {
            return null;
        }

        @Override
        public AuditSink getObject(Object... args) {
            return null;
        }

        @Override
        public AuditSink getIfAvailable() {
            return null;
        }

        @Override
        public AuditSink getIfUnique() {
            return null;
        }
    };

    private AuditProviders() {
    }

    public static ObjectProvider<AuditSink> none() {
        return NONE;
    }
}