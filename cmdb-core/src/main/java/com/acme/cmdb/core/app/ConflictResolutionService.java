package com.acme.cmdb.core.app;

import com.acme.cmdb.common.error.CmdbException;
import com.acme.cmdb.common.error.ErrorCode;
import com.acme.cmdb.core.domain.Candidate;
import com.acme.cmdb.core.domain.Ci;
import com.acme.cmdb.core.domain.ReconcileConflict;
import com.acme.cmdb.core.infra.CiMapper;
import com.acme.cmdb.core.infra.ReconcileConflictMapper;
import com.acme.cmdb.model.app.ModelService;
import com.acme.cmdb.model.domain.CiType;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Conflict console and manual arbitration (M2-3).
 *
 * <p>A decision never edits {@code ci} directly: applying a candidate value
 * goes through {@link CiWriteService#writeArbitrated} as a {@code manual}
 * source, so the primary write contract (validation, lock, optimistic version,
 * history, outbox, audit) is preserved. The manual decision deliberately
 * overrides field-level source authority - that is the point of an
 * arbitration - but it is recorded in {@code reconcile_conflict.resolution}
 * together with who decided it and why.</p>
 */
@Service
public class ConflictResolutionService {

    public static final String DECISION_CANDIDATE = "candidate";
    public static final String DECISION_KEEP = "keep";
    public static final String DECISION_IGNORE = "ignore";
    public static final String STATUS_MANUAL_RESOLVED = "manual_resolved";
    public static final String STATUS_IGNORED = "ignored";

    private static final java.util.Set<String> DECISIONS =
            java.util.Set.of(DECISION_CANDIDATE, DECISION_KEEP, DECISION_IGNORE);

    private final ReconcileConflictMapper conflictMapper;
    private final CiWriteService writeService;
    private final CiMapper ciMapper;
    private final ModelService modelService;

    public ConflictResolutionService(ReconcileConflictMapper conflictMapper,
                                     CiWriteService writeService, CiMapper ciMapper,
                                     ModelService modelService) {
        this.conflictMapper = conflictMapper;
        this.writeService = writeService;
        this.ciMapper = ciMapper;
        this.modelService = modelService;
    }

    public ConflictPage list(ConflictFilter filter) {
        return new ConflictPage(
                conflictMapper.findPage(filter.status(), filter.ciId(), filter.limit(),
                        filter.offset()),
                conflictMapper.count(filter.status(), filter.ciId()),
                filter.limit(), filter.offset());
    }

    public Map<String, Integer> countsByStatus() {
        return conflictMapper.countsByStatus();
    }

    @Transactional
    public ReconcileConflict resolve(UUID conflictId, ConflictResolveCommand command,
                                     String operator, String requestId) {
        if (command == null || command.decision() == null || command.decision().isBlank()) {
            throw invalid("decision is required: candidate/keep/ignore");
        }
        String decision = command.decision().trim().toLowerCase(java.util.Locale.ROOT);
        if (!DECISIONS.contains(decision)) {
            throw invalid("decision must be one of " + DECISIONS);
        }
        ReconcileConflict conflict = conflictMapper.findById(conflictId)
                .orElseThrow(() -> new CmdbException(ErrorCode.NOT_FOUND,
                        "Conflict not found: " + conflictId));
        if (!ReconcileConflict.STATUS_OPEN.equals(conflict.status())) {
            throw new CmdbException(ErrorCode.CONFLICT,
                    "Conflict is already " + conflict.status() + ": " + conflictId);
        }

        ReconcileConflict updated;
        if (DECISION_IGNORE.equals(decision)) {
            if (isBlank(command.comment())) {
                throw invalid("comment is required when ignoring a conflict");
            }
            Map<String, Object> resolution = resolution(decision, conflict, null, false,
                    command.comment());
            transition(conflict, STATUS_IGNORED, resolution, operator);
            updated = reload(conflictId);
        } else if (DECISION_KEEP.equals(decision)) {
            String current = currentValue(conflict);
            Map<String, Object> resolution = resolution(decision, conflict, current, false,
                    command.comment());
            transition(conflict, STATUS_MANUAL_RESOLVED, resolution, operator);
            updated = reload(conflictId);
        } else {
            Candidate candidate = candidateAt(conflict, command.candidateIndex());
            applyCandidate(conflict, candidate, operator, command.comment(), requestId);
            Map<String, Object> resolution = resolution(decision, conflict, candidate.value(),
                    true, command.comment());
            resolution.put("candidate_index", command.candidateIndex());
            resolution.put("source", candidate.source());
            transition(conflict, STATUS_MANUAL_RESOLVED, resolution, operator);
            updated = reload(conflictId);
        }

        // A resolution applies to the whole (CI, attribute) pair: older open
        // rows for the same attribute are superseded instead of lingering.
        Map<String, Object> superseded = new LinkedHashMap<>();
        superseded.put("decision", "superseded");
        superseded.put("by_conflict", conflictId.toString());
        conflictMapper.resolveSiblings(conflict.ciId(), conflict.attrCode(), conflictId,
                updated.status(), superseded, operator);
        return updated;
    }

    // ------------------------------------------------------------------

    private void applyCandidate(ReconcileConflict conflict, Candidate candidate, String operator,
                                String comment, String requestId) {
        Ci ci = ciMapper.findById(conflict.ciId())
                .orElseThrow(() -> new CmdbException(ErrorCode.NOT_FOUND,
                        "CI not found for conflict: " + conflict.ciId()));
        String typeCode = typeCodeOf(ci.typeId());
        CiWriteCommand cmd = new CiWriteCommand("manual", typeCode, ci.uniqueKey(), ci.name(),
                Map.of(), Map.of(), operator, List.of(), null, null, null, null, null,
                requestId);
        writeService.writeArbitrated(cmd, Map.of(conflict.attrCode(), candidate.value()));
    }

    private String currentValue(ReconcileConflict conflict) {
        return ciMapper.findById(conflict.ciId())
                .map(ci -> ci.attrs().get(conflict.attrCode()))
                .map(String::valueOf)
                .orElse(null);
    }

    private String typeCodeOf(long typeId) {
        for (CiType type : modelService.listTypes()) {
            if (type.id() != null && type.id() == typeId) {
                return type.code();
            }
        }
        throw new CmdbException(ErrorCode.NOT_FOUND, "CI type not found: " + typeId);
    }

    private void transition(ReconcileConflict conflict, String status,
                            Map<String, Object> resolution, String operator) {
        if (conflictMapper.resolve(conflict.id(), status, resolution, operator) == 0) {
            throw new CmdbException(ErrorCode.CONFLICT,
                    "Conflict was resolved concurrently: " + conflict.id());
        }
    }

    private ReconcileConflict reload(UUID id) {
        return conflictMapper.findById(id).orElseThrow();
    }

    private static Candidate candidateAt(ReconcileConflict conflict, Integer index) {
        if (index == null || index < 0 || index >= conflict.candidates().size()) {
            throw invalid("candidate_index must point to one of "
                    + conflict.candidates().size() + " candidates");
        }
        return conflict.candidates().get(index);
    }

    private static Map<String, Object> resolution(String decision, ReconcileConflict conflict,
                                                  Object value, boolean applied, String comment) {
        Map<String, Object> resolution = new LinkedHashMap<>();
        resolution.put("decision", decision);
        resolution.put("attr_code", conflict.attrCode());
        resolution.put("value", value);
        resolution.put("applied", applied);
        if (!isBlank(comment)) {
            resolution.put("comment", comment.trim());
        }
        return resolution;
    }

    private static boolean isBlank(String value) {
        return value == null || value.isBlank();
    }

    private static CmdbException invalid(String message) {
        return new CmdbException(ErrorCode.INVALID_REQUEST, message);
    }
}