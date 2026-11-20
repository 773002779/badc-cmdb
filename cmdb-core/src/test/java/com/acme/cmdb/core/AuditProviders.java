package com.acme.cmdb.core;

import com.acme.cmdb.common.audit.AuditSink;
import org.springframework.beans.factory.ObjectProvider;

import java.util.stream.Stream;

/**
 * {@link ObjectProvider} stubs for tests that construct {@code CiWriteService}
 * by hand. {@link #none()} reproduces a context without an {@code AuditSink}
 * bean: the write path must be a no-op, never fail. {@link #of(AuditSink)} wraps
 * a specific sink (throwing, recording, ...).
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

        @Override
        public Stream<AuditSink> orderedStream() {
            return Stream.empty();
        }
    };

    private AuditProviders() {
    }

    public static ObjectProvider<AuditSink> none() {
        return NONE;
    }

    public static ObjectProvider<AuditSink> of(AuditSink sink) {
        return new ObjectProvider<>() {
            @Override
            public AuditSink getObject() {
                return sink;
            }

            @Override
            public AuditSink getObject(Object... args) {
                return sink;
            }

            @Override
            public AuditSink getIfAvailable() {
                return sink;
            }

            @Override
            public AuditSink getIfUnique() {
                return sink;
            }

            @Override
            public Stream<AuditSink> orderedStream() {
                return Stream.of(sink);
            }
        };
    }

    /** A sink that always fails, used to prove a broken audit sink cannot fail the write. */
    public static final class ThrowingAuditSink implements AuditSink {
        @Override
        public void record(com.acme.cmdb.common.audit.AuditEntry entry) {
            throw new IllegalStateException("simulated audit sink failure");
        }
    }
}