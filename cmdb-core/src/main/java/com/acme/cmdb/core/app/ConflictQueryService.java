package com.acme.cmdb.core.app;

import com.acme.cmdb.core.infra.ReconcileConflictMapper;
import org.springframework.stereotype.Service;

import java.util.Map;
import java.util.UUID;

/**
 * Read-only access to the conflict queue for other modules.
 *
 * <p>The quality engine scores "accuracy" from unresolved multi-source
 * conflicts, but it must not read {@code reconcile_conflict} directly.</p>
 */
@Service
public class ConflictQueryService {

    private final ReconcileConflictMapper conflictMapper;

    public ConflictQueryService(ReconcileConflictMapper conflictMapper) {
        this.conflictMapper = conflictMapper;
    }

    public Map<UUID, Integer> openCountsByCi() {
        return conflictMapper.openCounts();
    }
}
