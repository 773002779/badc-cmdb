package com.acme.cmdb.core;

import com.acme.cmdb.common.audit.AuditEntry;
import com.acme.cmdb.common.audit.AuditSink;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

/** In-memory {@link AuditSink} used by the write-path tests (Task 10 owns the real one). */
public class RecordingAuditSink implements AuditSink {

    private final List<AuditEntry> entries = new CopyOnWriteArrayList<>();

    @Override
    public void record(AuditEntry entry) {
        entries.add(entry);
    }

    public List<AuditEntry> entries() {
        return List.copyOf(entries);
    }

    public List<AuditEntry> byAction(String action) {
        return entries.stream().filter(entry -> action.equals(entry.action())).toList();
    }

    public void clear() {
        entries.clear();
    }
}