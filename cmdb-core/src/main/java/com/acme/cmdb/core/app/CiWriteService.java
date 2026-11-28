package com.acme.cmdb.core.app;

import com.acme.cmdb.common.audit.AuditEntry;
import com.acme.cmdb.common.audit.AuditSink;
import com.acme.cmdb.common.error.CmdbException;
import com.acme.cmdb.common.error.ErrorCode;
import com.acme.cmdb.core.domain.Candidate;
import com.acme.cmdb.core.domain.Ci;
import com.acme.cmdb.core.domain.CiAttrVersion;
import com.acme.cmdb.core.domain.CiHistory;
import com.acme.cmdb.core.domain.CiLock;
import com.acme.cmdb.core.domain.CiTag;
import com.acme.cmdb.core.domain.DatetimeValues;
import com.acme.cmdb.core.domain.OutboxEvent;
import com.acme.cmdb.core.domain.ReconcileConflict;
import com.acme.cmdb.core.domain.UuidV7;
import com.acme.cmdb.core.domain.Values;
import com.acme.cmdb.core.infra.CiAttrVersionMapper;
import com.acme.cmdb.core.infra.CiHistoryMapper;
import com.acme.cmdb.core.infra.CiLockMapper;
import com.acme.cmdb.core.infra.CiMapper;
import com.acme.cmdb.core.infra.CiTagMapper;
import com.acme.cmdb.core.infra.OutboxMapper;
import com.acme.cmdb.core.infra.ReconcileConflictMapper;
import com.acme.cmdb.model.app.ModelService;
import com.acme.cmdb.model.domain.AttrDef;
import com.acme.cmdb.model.domain.CiType;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.UUID;

/**
 * The single write path for configuration items.
 *
 * <p>One call runs in one transaction and performs, in order:</p>
 * <ol>
 *   <li>command/type/unique-key validation (meta-model errors keep their code:
 *       {@code CMDB-4001} for a malformed command, {@code CMDB-4040} for an
 *       unknown type, {@code CMDB-4220} from {@link ModelService#validate} or for
 *       an undeclared attribute code);</li>
 *   <li>lookup of the CI by {@code (type_id, unique_key)} and a
 *       {@code SELECT ... FOR UPDATE} on the row, so value writes and lock
 *       mutations serialize (review C1);</li>
 *   <li>core-column resolution (name/status/env/owner_id/org_unit_id) including
 *       {@code ci_lock} skipping;</li>
 *   <li>field-level authority arbitration per attribute
 *       ({@link AuthorityResolver}) and {@code reconcile_conflict} creation;
 *       losing observations are stored with {@code applied=false} (review N2 /
 *       I1-gap);</li>
 *   <li>persistence of {@code ci}, {@code ci_attr_version}, {@code ci_tag},
 *       {@code ci_history}, {@code ci_lock} and exactly one {@code outbox_event}
 *       row for every write that changes {@code version}; exactly one
 *       {@code ci_history(update)} row is written per version bump, and the lock
 *       delta is carried by an {@code locks} array in the {@code ci.updated}
 *       payload (reviews N1/NB1).</li>
 * </ol>
 *
 * <p>Idempotency: a write that produces no attribute/tag/core-column change and
 * no new lock does not bump {@code version}, does not add history/attribute
 * history rows and does not emit an outbox event. Conflicted/overridden
 * observations are still recorded in {@code ci_attr_version} (with
 * {@code applied=false}) and, for conflicts, in {@code reconcile_conflict}; they
 * are never dropped silently. A duplicate {@code unique_key} on insert maps to
 * {@code CMDB-4091}; an optimistic-lock mismatch on update maps to
 * {@code CMDB-4120}.</p>
 *
 * <p>Every skipped locked field and every new lock is audited through the
 * optional {@link AuditSink}: {@code ObjectProvider} is used on purpose, so a
 * context without an {@code AuditSink} bean is a no-op (Task 10 owns the real
 * bean; no {@code @ConditionalOnMissingBean} default is reintroduced). Audit
 * entries are flushed <em>after commit</em> when a transaction is active, so a
 * rolled-back write leaves no audit trail (review N5).</p>
 */
@Service
public class CiWriteService {

    private static final System.Logger LOG = System.getLogger(CiWriteService.class.getName());

    private static final Set<String> SOURCES = Set.of("cloud_api", "agent", "manual", "import", "api");
    private static final String MANUAL = "manual";

    private static final Set<String> CORE_LOCK_CODES =
            Set.of("name", "status", "env", "owner_id", "org_unit_id");

    private static final String AUDIT_SKIP_LOCKED = "ci.skip_locked";
    private static final String AUDIT_LOCK = "ci.lock";

    private static final int MAX_NAME = 256;
    private static final int MAX_OPERATOR = 128;
    private static final int MAX_REQUEST_ID = 64;
    private static final int MAX_ATTR_CODE = 64;
    private static final int MAX_TAG_KEY = 64;
    private static final int MAX_TAG_VALUE = 256;
    private static final int MAX_STATUS = 16;
    private static final int MAX_ENV = 16;
    private static final BigDecimal MAX_CONFIDENCE = BigDecimal.ONE;
    private static final BigDecimal INITIAL_CONFIDENCE = new BigDecimal("1.00");

    private final ModelService modelService;
    private final UniqueKeyBuilder uniqueKeyBuilder;
    private final AuthorityResolver authorityResolver;
    private final CiMapper ciMapper;
    private final CiAttrVersionMapper attrVersionMapper;
    private final CiHistoryMapper historyMapper;
    private final CiTagMapper tagMapper;
    private final CiLockMapper lockMapper;
    private final ReconcileConflictMapper conflictMapper;
    private final OutboxMapper outboxMapper;
    private final ObjectProvider<AuditSink> auditSinks;

    public CiWriteService(ModelService modelService, UniqueKeyBuilder uniqueKeyBuilder,
                          AuthorityResolver authorityResolver, CiMapper ciMapper,
                          CiAttrVersionMapper attrVersionMapper, CiHistoryMapper historyMapper,
                          CiTagMapper tagMapper, CiLockMapper lockMapper,
                          ReconcileConflictMapper conflictMapper, OutboxMapper outboxMapper,
                          ObjectProvider<AuditSink> auditSinks) {
        this.modelService = modelService;
        this.uniqueKeyBuilder = uniqueKeyBuilder;
        this.authorityResolver = authorityResolver;
        this.ciMapper = ciMapper;
        this.attrVersionMapper = attrVersionMapper;
        this.historyMapper = historyMapper;
        this.tagMapper = tagMapper;
        this.lockMapper = lockMapper;
        this.conflictMapper = conflictMapper;
        this.outboxMapper = outboxMapper;
        this.auditSinks = auditSinks;
    }

    @Transactional
    public CiWriteResult write(CiWriteCommand cmd) {
        return write(cmd, Map.of(), Map.of());
    }

    /**
     * Manual arbitration path: the listed attributes are applied as-is by the
     * operator, bypassing field-level authority. Used only by conflict
     * resolution ({@code POST /reconcile/conflicts/{id}/resolve}); the source
     * must be {@code manual} and the value still passes meta-model validation.
     */
    @Transactional
    public CiWriteResult writeArbitrated(CiWriteCommand cmd, Map<String, Object> forcedAttrs) {
        return write(cmd, Map.of(), forcedAttrs);
    }

    /**
     * Package-private entry point for the reconciler/collector layer and the
     * tests: passes co-observed candidates of one reconciliation round. It is not
     * part of the HTTP DTO path, so an API caller cannot fabricate another
     * source's observation.
     */
    @Transactional
    CiWriteResult write(CiWriteCommand cmd, Map<String, List<Candidate>> candidateValues) {
        return write(cmd, candidateValues, Map.of());
    }

    @Transactional
    CiWriteResult write(CiWriteCommand cmd, Map<String, List<Candidate>> candidateValues,
                        Map<String, Object> forcedAttrs) {
        Objects.requireNonNull(cmd, "cmd");
        String source = requireSource(cmd.source());
        Map<String, Object> forced = forcedAttrs == null ? Map.of()
                : new LinkedHashMap<>(forcedAttrs);
        if (!forced.isEmpty() && !MANUAL.equals(source)) {
            throw invalid("forced attributes require source " + MANUAL);
        }
        String typeCode = requireText(cmd.typeCode(), "typeCode");
        String operator = normalizeOperator(cmd.operator(), source);
        String requestId = normalizeRequestId(cmd.requestId());
        Long expectedVersion = validateExpectedVersion(cmd.expectedVersion());
        List<String> lockAttrs = normalizeLockAttrs(cmd.lockAttrs(), source);
        Map<String, List<Candidate>> explicitCandidates = validateCandidates(candidateValues);

        CiType type = modelService.getType(typeCode);
        String uniqueKey = uniqueKeyBuilder.normalize(requireText(cmd.uniqueKey(), "uniqueKey"));
        Instant now = Instant.now();

        Ci existing = ciMapper.findByTypeIdAndUniqueKey(type.id(), uniqueKey).orElse(null);
        if (existing != null) {
            // Review C1: serialize value writes and lock mutations on the row.
            existing = ciMapper.findForUpdate(existing.id()).orElse(null);
        }
        if (existing != null && expectedVersion != null && expectedVersion != existing.version()) {
            throw preconditionFailed(existing.id(), expectedVersion, existing.version());
        }
        UUID ciId = existing == null ? UuidV7.generate() : existing.id();

        Map<String, AttrDef> attrDefs = indexAttrs(modelService.attrsOf(type.id()));
        Map<String, Object> validationAttrs = new LinkedHashMap<>(cmd.attrs());
        forced.forEach(validationAttrs::putIfAbsent);
        assertKnownAttributes(typeCode, validationAttrs, explicitCandidates, attrDefs);
        assertValidLockCodes(lockAttrs, attrDefs);

        Set<String> lockedAttrCodes = existing == null ? Set.of() : lockMapper.findAttrCodes(existing.id());
        List<String> skippedLocked = new ArrayList<>();
        List<String> conflicts = new ArrayList<>();
        List<AuditEntry> pendingAudits = new ArrayList<>();

        CoreValues core = resolveCoreValues(cmd, existing, source, lockedAttrCodes, skippedLocked);

        Map<String, Object> previousAttrs = existing == null ? Map.of() : existing.attrs();
        Map<String, CiAttrVersion> provenance = existing == null
                ? Map.of() : attrVersionMapper.findLatestByCi(existing.id());

        Map<String, Object> resolvedValues = new LinkedHashMap<>();
        Map<String, ResolvedAttr> resolvedProvenance = new LinkedHashMap<>();
        List<CiAttrVersion> unappliedObservations = new ArrayList<>();

        for (String attrCode : attributeCodes(validationAttrs, explicitCandidates)) {
            AttrDef definition = attrDefs.get(attrCode);
            if (forced.containsKey(attrCode)) {
                // Manual arbitration: the operator's decision wins over
                // source authority, but still goes through canonicalisation,
                // meta-model validation, history, outbox and audit.
                Object value = canonicalAttrValue(forced.get(attrCode), definition);
                Object previous = previousAttrs.get(attrCode);
                if (existing == null && value == null) {
                    continue;
                }
                if (existing != null && sameAttrValue(previous, value, definition)) {
                    continue;
                }
                resolvedValues.put(attrCode, value);
                resolvedProvenance.put(attrCode, new ResolvedAttr(value, MANUAL,
                        Candidate.DEFAULT_CONFIDENCE));
                continue;
            }
            if (lockedAttrCodes.contains(attrCode) && !MANUAL.equals(source)) {
                skippedLocked.add(attrCode);
                continue;
            }
            List<Candidate> incoming = new ArrayList<>();
            List<Candidate> explicit = explicitCandidates.get(attrCode);
            if (explicit != null) {
                incoming.addAll(explicit);
            }
            if (cmd.attrs().containsKey(attrCode)) {
                incoming.add(new Candidate(source, cmd.attrs().get(attrCode),
                        Candidate.DEFAULT_CONFIDENCE, now));
            }
            Candidate stored = storedCandidate(existing, attrCode, provenance, previousAttrs);
            if (incoming.isEmpty() && stored == null) {
                continue;
            }

            boolean datetime = isDatetime(definition);
            if (datetime) {
                incoming = normalizeDatetimeCandidates(incoming);
                stored = normalizeDatetimeCandidate(stored);
            }

            ResolveResult resolved = authorityResolver.resolve(attrCode, incoming, stored,
                    definition == null ? null : definition.authority());
            for (Candidate observation : resolved.observations()) {
                // Review N2/I1-gap: an observation that lost the arbitration is
                // recorded but must never become the "stored value" baseline.
                unappliedObservations.add(CiAttrVersion.observation(ciId, attrCode,
                        observation.value(), observation.source(),
                        observation.effectiveConfidence(), operator, now, requestId));
            }
            if (resolved.conflict()) {
                conflicts.add(attrCode);
                conflictMapper.insert(ReconcileConflict.open(ciId, attrCode, resolved.candidates(),
                        now));
                continue; // keep the stored value untouched
            }

            Object value = canonicalAttrValue(resolved.value(), definition);
            Object previous = previousAttrs.get(attrCode);
            if (existing == null && value == null) {
                continue;
            }
            if (existing != null && sameAttrValue(previous, value, definition)) {
                continue;
            }
            resolvedValues.put(attrCode, value);
            resolvedProvenance.put(attrCode, new ResolvedAttr(value, resolved.source(),
                    resolved.confidence()));
        }

        Map<String, String> previousTags = existing == null ? Map.of() : tagMapper.findByCi(ciId);
        skippedLocked.sort(null);
        Map<String, String> tagChanges = tagChanges(cmd.tags(), previousTags);
        Map<String, Object> effectiveAttrs = new LinkedHashMap<>(previousAttrs);
        resolvedValues.forEach((attrCode, value) -> {
            if (value == null) {
                effectiveAttrs.remove(attrCode);
            } else {
                effectiveAttrs.put(attrCode, value);
            }
        });

        // Authoritative meta-model validation of the *resulting* attribute set;
        // CMDB-4220 propagates unchanged. Locked attributes were excluded above
        // because they are not applied at all ("skip and report", API design 1.3).
        modelService.validate(typeCode, effectiveAttrs);

        List<CiWriteResult.Change> dataChanges = new ArrayList<>();
        if (existing == null) {
            dataChanges.add(new CiWriteResult.Change("name", null, core.name()));
            if (core.status() != null) {
                dataChanges.add(new CiWriteResult.Change("status", null, core.status()));
            }
            if (core.env() != null) {
                dataChanges.add(new CiWriteResult.Change("env", null, core.env()));
            }
            if (core.ownerId() != null) {
                dataChanges.add(new CiWriteResult.Change("owner_id", null, core.ownerId()));
            }
            if (core.orgUnitId() != null) {
                dataChanges.add(new CiWriteResult.Change("org_unit_id", null, core.orgUnitId()));
            }
        } else {
            if (core.name() != null && !Objects.equals(core.name(), existing.name())) {
                dataChanges.add(new CiWriteResult.Change("name", existing.name(), core.name()));
            }
            if (core.status() != null && !Objects.equals(core.status(), existing.status())) {
                dataChanges.add(new CiWriteResult.Change("status", existing.status(), core.status()));
            }
            if (core.env() != null && !Objects.equals(core.env(), existing.env())) {
                dataChanges.add(new CiWriteResult.Change("env", existing.env(), core.env()));
            }
            if (core.ownerId() != null && !Objects.equals(core.ownerId(), existing.ownerId())) {
                dataChanges.add(new CiWriteResult.Change("owner_id", existing.ownerId(),
                        core.ownerId()));
            }
            if (core.orgUnitId() != null && !Objects.equals(core.orgUnitId(), existing.orgUnitId())) {
                dataChanges.add(new CiWriteResult.Change("org_unit_id", existing.orgUnitId(),
                        core.orgUnitId()));
            }
        }
        resolvedValues.forEach((attrCode, value) -> dataChanges.add(new CiWriteResult.Change(
                "attrs." + attrCode, previousAttrs.get(attrCode), value)));
        tagChanges.forEach((key, value) -> dataChanges.add(new CiWriteResult.Change(
                "tags." + key, previousTags.get(key), value)));

        Set<String> locksBefore = new TreeSet<>(lockedAttrCodes);
        Set<String> locksAfter = new TreeSet<>(locksBefore);
        List<String> newlyLocked = new ArrayList<>();
        for (String attrCode : lockAttrs) {
            if (!locksBefore.contains(attrCode)) {
                newlyLocked.add(attrCode);
                locksAfter.add(attrCode);
            }
        }
        boolean locksChanged = !newlyLocked.isEmpty();
        List<CiWriteResult.LockChange> lockChanges = lockChanges(locksBefore, locksAfter);

        if (locksChanged) {
            pendingAudits.add(lockAudit(operator, ciId, source, locksBefore, locksAfter, requestId));
        }
        if (!skippedLocked.isEmpty()) {
            pendingAudits.add(skipAudit(operator, ciId, source, skippedLocked, locksAfter,
                    cmd, requestId));
        }

        Map<String, String> effectiveTags = new LinkedHashMap<>(previousTags);
        tagChanges.forEach((key, value) -> {
            if (value == null) {
                effectiveTags.remove(key);
            } else {
                effectiveTags.put(key, value);
            }
        });

        if (existing == null) {
            return create(ciId, type, typeCode, uniqueKey, source, operator, requestId, core,
                    effectiveAttrs, effectiveTags, resolvedProvenance, unappliedObservations,
                    newlyLocked, lockChanges, skippedLocked, conflicts, dataChanges,
                    pendingAudits, now);
        }
        return update(existing, typeCode, source, operator, requestId, core, effectiveAttrs,
                effectiveTags, previousTags, resolvedValues, resolvedProvenance,
                unappliedObservations, tagChanges, newlyLocked, locksChanged, lockChanges,
                skippedLocked, conflicts, dataChanges, pendingAudits, now);
    }

    // ------------------------------------------------------------------
    // Create / update
    // ------------------------------------------------------------------

    private CiWriteResult create(UUID ciId, CiType type, String typeCode, String uniqueKey,
                                 String source, String operator, String requestId,
                                 CoreValues core, Map<String, Object> effectiveAttrs,
                                 Map<String, String> effectiveTags,
                                 Map<String, ResolvedAttr> resolvedProvenance,
                                 List<CiAttrVersion> unappliedObservations,
                                 List<String> newlyLocked,
                                 List<CiWriteResult.LockChange> lockChanges,
                                 List<String> skippedLocked,
                                 List<String> conflicts, List<CiWriteResult.Change> dataChanges,
                                 List<AuditEntry> pendingAudits, Instant now) {
        Ci ci = new Ci(ciId, Ci.DEFAULT_TENANT, type.id(), core.name(), uniqueKey, core.status(),
                core.env(), core.ownerId(), core.orgUnitId(), null, INITIAL_CONFIDENCE, source,
                effectiveAttrs, 1L, null, now, now, operator, operator);
        try {
            ciMapper.insert(ci);
        } catch (DuplicateKeyException e) {
            throw duplicateUniqueKey(uniqueKey);
        }

        for (Map.Entry<String, Object> entry : effectiveAttrs.entrySet()) {
            ResolvedAttr resolved = resolvedProvenance.get(entry.getKey());
            if (resolved == null) {
                continue;
            }
            attrVersionMapper.insert(CiAttrVersion.of(ciId, entry.getKey(), entry.getValue(),
                    resolved.source(), resolved.confidence(), operator, now, requestId));
        }
        persistObservations(unappliedObservations);
        effectiveTags.forEach((key, value) -> tagMapper.upsert(new CiTag(ciId, key, value)));
        if (!newlyLocked.isEmpty()) {
            applyLocks(ciId, newlyLocked, operator, now);
        }
        Map<String, Object> snapshot = ci.snapshot(typeCode, effectiveTags);
        historyMapper.insert(CiHistory.of(ciId, CiHistory.CREATE, null, snapshot, operator,
                source, requestId, now));
        // Task 10: every committed create/update is audited, not only lock changes.
        pendingAudits.add(changeAudit(operator, "ci.create", ciId, null, snapshot, requestId));
        // A create has no prior lock set to diff against: the initial locks are
        // part of creation (ci_lock row + ci.lock audit), not a ci.updated delta.
        emitOutbox(ciId, 1L, OutboxEvent.EVENT_CI_CREATED, dataChanges, null, source,
                typeCode, ci, now);
        flushAudits(pendingAudits);
        return new CiWriteResult(ciId, true, 1L, skippedLocked, conflicts, dataChanges,
                lockChanges);
    }

    private CiWriteResult update(Ci existing, String typeCode, String source, String operator,
                                 String requestId, CoreValues core,
                                 Map<String, Object> effectiveAttrs,
                                 Map<String, String> effectiveTags,
                                 Map<String, String> previousTags,
                                 Map<String, Object> resolvedValues,
                                 Map<String, ResolvedAttr> resolvedProvenance,
                                 List<CiAttrVersion> unappliedObservations,
                                 Map<String, String> tagChanges, List<String> newlyLocked,
                                 boolean locksChanged,
                                 List<CiWriteResult.LockChange> lockChanges,
                                 List<String> skippedLocked, List<String> conflicts,
                                 List<CiWriteResult.Change> dataChanges,
                                 List<AuditEntry> pendingAudits, Instant now) {
        if (dataChanges.isEmpty() && !locksChanged) {
            // Idempotent write: no version bump, no history, no outbox. Conflicted
            // and overridden observations are still persisted, marked applied=false.
            persistObservations(unappliedObservations);
            flushAudits(pendingAudits);
            return new CiWriteResult(existing.id(), false, existing.version(), skippedLocked,
                    conflicts, List.of(), List.of());
        }

        long newVersion = existing.version() + 1;
        Ci updated = existing.changed(
                core.name() == null ? existing.name() : core.name(),
                core.status() == null ? existing.status() : core.status(),
                core.env() == null ? existing.env() : core.env(),
                core.ownerId() == null ? existing.ownerId() : core.ownerId(),
                core.orgUnitId() == null ? existing.orgUnitId() : core.orgUnitId(),
                effectiveAttrs, newVersion, now, operator);
        int affected = ciMapper.update(updated, existing.version());
        if (affected == 0) {
            long actualVersion = ciMapper.findById(existing.id()).map(Ci::version).orElse(-1L);
            throw preconditionFailed(existing.id(), existing.version(), actualVersion);
        }

        if (locksChanged) {
            applyLocks(existing.id(), newlyLocked, operator, now);
        }
        for (Map.Entry<String, Object> entry : resolvedValues.entrySet()) {
            ResolvedAttr resolved = resolvedProvenance.get(entry.getKey());
            attrVersionMapper.insert(CiAttrVersion.of(existing.id(), entry.getKey(),
                    entry.getValue(), resolved.source(), resolved.confidence(), operator, now,
                    requestId));
        }
        persistObservations(unappliedObservations);
        tagChanges.forEach((key, value) -> {
            if (value == null) {
                tagMapper.delete(existing.id(), key);
            } else {
                tagMapper.upsert(new CiTag(existing.id(), key, value));
            }
        });

        Map<String, Object> before = existing.snapshot(typeCode, previousTags);
        Map<String, Object> after = updated.snapshot(typeCode, effectiveTags);
        // Review NB1: exactly one ci_history(update) row per version bump, no
        // matter whether the change is a data change, a lock change or both.
        historyMapper.insert(CiHistory.of(existing.id(), CiHistory.UPDATE, before, after,
                operator, source, requestId, now));
        pendingAudits.add(changeAudit(operator, "ci.update", existing.id(), before, after,
                requestId));
        // Review N1/NB1: every write that changes the version emits exactly one
        // ci.updated event; the lock delta has its own `locks` array.
        emitOutbox(existing.id(), newVersion, OutboxEvent.EVENT_CI_UPDATED, dataChanges,
                lockChanges, source, typeCode, updated, now);
        flushAudits(pendingAudits);
        return new CiWriteResult(existing.id(), false, newVersion, skippedLocked, conflicts,
                dataChanges, lockChanges);
    }

    // ------------------------------------------------------------------
    // Core columns (name/status/env/owner_id/org_unit_id)
    // ------------------------------------------------------------------

    private CoreValues resolveCoreValues(CiWriteCommand cmd, Ci existing, String source,
                                         Set<String> locked, List<String> skippedLocked) {
        String name = resolveName(cmd.name(), existing);
        if (name != null && existing != null && isLocked(locked, "name") && !MANUAL.equals(source)) {
            skippedLocked.add("name");
            name = null;
        }

        String status = normalizeStatus(cmd.status());
        if (status != null && existing != null && isLocked(locked, "status") && !MANUAL.equals(source)) {
            skippedLocked.add("status");
            status = null;
        }
        if (existing == null && status == null) {
            status = Ci.STATUS_IN_USE;
        }

        String env = normalizeEnv(cmd.env());
        if (env != null && existing != null && isLocked(locked, "env") && !MANUAL.equals(source)) {
            skippedLocked.add("env");
            env = null;
        }

        Long ownerId = validateId(cmd.ownerId(), "ownerId");
        if (ownerId != null && existing != null && isLocked(locked, "owner_id")
                && !MANUAL.equals(source)) {
            skippedLocked.add("owner_id");
            ownerId = null;
        }

        Long orgUnitId = validateId(cmd.orgUnitId(), "orgUnitId");
        if (orgUnitId != null && existing != null && isLocked(locked, "org_unit_id")
                && !MANUAL.equals(source)) {
            skippedLocked.add("org_unit_id");
            orgUnitId = null;
        }
        return new CoreValues(name, status, env, ownerId, orgUnitId);
    }

    private static String resolveName(String name, Ci existing) {
        if (name == null) {
            if (existing == null) {
                throw invalid("name is required");
            }
            return null;
        }
        if (name.isBlank()) {
            throw invalid("name must not be empty");
        }
        String normalized = name.trim();
        checkMaxLength(normalized, "name", MAX_NAME);
        return normalized;
    }

    private static String normalizeStatus(String status) {
        return normalizeCoreText(status, "status", MAX_STATUS);
    }

    private static String normalizeEnv(String env) {
        return normalizeCoreText(env, "env", MAX_ENV);
    }

    private static String normalizeCoreText(String value, String field, int maxLength) {
        if (value == null) {
            return null;
        }
        if (value.isBlank()) {
            throw invalid(field + " must not be empty");
        }
        String normalized = value.trim();
        checkMaxLength(normalized, field, maxLength);
        return normalized;
    }

    private static Long validateId(Long value, String field) {
        if (value == null) {
            return null;
        }
        if (value < 1) {
            throw invalid(field + " must be positive: " + value);
        }
        return value;
    }

    private static boolean isLocked(Set<String> locked, String code) {
        return locked.contains(code);
    }

    // ------------------------------------------------------------------
    // Candidate assembly, datetime handling and validation
    // ------------------------------------------------------------------

    private static Candidate storedCandidate(Ci existing, String attrCode,
                                             Map<String, CiAttrVersion> provenance,
                                             Map<String, Object> previousAttrs) {
        if (existing == null) {
            return null;
        }
        CiAttrVersion last = provenance.get(attrCode);
        if (last != null) {
            return new Candidate(last.source(), last.value(), last.confidence(), last.changedAt());
        }
        if (previousAttrs.containsKey(attrCode)) {
            return new Candidate(existing.source(), previousAttrs.get(attrCode),
                    existing.confidence(), existing.updatedAt());
        }
        return null;
    }

    private static boolean isDatetime(AttrDef definition) {
        return definition != null && AttrDef.TYPE_DATETIME.equals(definition.dataType());
    }

    private static List<Candidate> normalizeDatetimeCandidates(List<Candidate> candidates) {
        List<Candidate> normalized = new ArrayList<>(candidates.size());
        for (Candidate candidate : candidates) {
            normalized.add(normalizeDatetimeCandidate(candidate));
        }
        return normalized;
    }

    private static Candidate normalizeDatetimeCandidate(Candidate candidate) {
        if (candidate == null) {
            return null;
        }
        Object canonical = DatetimeValues.parse(candidate.value())
                .map(instant -> (Object) instant)
                .orElse(candidate.value());
        return new Candidate(candidate.source(), canonical, candidate.confidence(),
                candidate.at());
    }

    private static Object canonicalAttrValue(Object value, AttrDef definition) {
        return isDatetime(definition) && value != null ? DatetimeValues.canonical(value) : value;
    }

    private static boolean sameAttrValue(Object previous, Object value, AttrDef definition) {
        if (isDatetime(definition)) {
            var left = DatetimeValues.parse(previous);
            var right = DatetimeValues.parse(value);
            if (left.isPresent() && right.isPresent()) {
                return left.get().equals(right.get());
            }
        }
        return Values.sameValue(previous, value);
    }

    private static String requireSource(String source) {
        String normalized = source == null ? null : source.trim().toLowerCase(Locale.ROOT);
        if (normalized == null || normalized.isEmpty()) {
            throw invalid("source is required");
        }
        if (!SOURCES.contains(normalized)) {
            throw invalid("source must be one of " + SOURCES + ": " + source);
        }
        return normalized;
    }

    private static String normalizeOperator(String operator, String source) {
        String normalized = trimToNull(operator);
        checkMaxLength(normalized, "operator", MAX_OPERATOR);
        return normalized == null ? source : normalized;
    }

    private static String normalizeRequestId(String requestId) {
        String normalized = trimToNull(requestId);
        checkMaxLength(normalized, "requestId", MAX_REQUEST_ID);
        return normalized;
    }

    private static Long validateExpectedVersion(Long expectedVersion) {
        if (expectedVersion != null && expectedVersion < 1) {
            throw invalid("expectedVersion must be >= 1: " + expectedVersion);
        }
        return expectedVersion;
    }

    private static List<String> normalizeLockAttrs(List<String> lockAttrs, String source) {
        if (lockAttrs == null || lockAttrs.isEmpty()) {
            return List.of();
        }
        if (!MANUAL.equals(source)) {
            throw invalid("lockAttrs may only be used by source 'manual' (was " + source + ")");
        }
        List<String> normalized = new ArrayList<>();
        for (String attrCode : lockAttrs) {
            String code = requireText(attrCode, "lockAttrs entry");
            checkMaxLength(code, "lockAttrs entry", MAX_ATTR_CODE);
            if (!normalized.contains(code)) {
                normalized.add(code);
            }
        }
        return List.copyOf(normalized);
    }

    /**
     * Review N8: a lock code must be a core column or an attribute declared by
     * the type (the effective set already contains inherited attributes).
     */
    private static void assertValidLockCodes(List<String> lockAttrs,
                                             Map<String, AttrDef> attrDefs) {
        for (String code : lockAttrs) {
            if (!CORE_LOCK_CODES.contains(code) && !attrDefs.containsKey(code)) {
                throw new CmdbException(ErrorCode.INVALID_REQUEST,
                        "lockAttrs contains an unknown field '" + code
                                + "': expected a core column " + CORE_LOCK_CODES
                                + " or an attribute declared by the CI type",
                        Map.of("lockAttrs", code));
            }
        }
    }

    private static Map<String, List<Candidate>> validateCandidates(
            Map<String, List<Candidate>> candidates) {
        if (candidates == null || candidates.isEmpty()) {
            return Map.of();
        }
        Map<String, List<Candidate>> normalized = new LinkedHashMap<>();
        candidates.forEach((attrCode, values) -> {
            String code = requireText(attrCode, "candidates attribute code");
            checkMaxLength(code, "candidates attribute code", MAX_ATTR_CODE);
            List<Candidate> checked = new ArrayList<>();
            if (values != null) {
                for (Candidate candidate : values) {
                    if (candidate == null) {
                        continue;
                    }
                    requireSource(candidate.source());
                    if (candidate.confidence() != null) {
                        if (candidate.confidence().signum() < 0
                                || candidate.confidence().compareTo(MAX_CONFIDENCE) > 0) {
                            throw validationFailed("candidate confidence is out of range",
                                    Map.of(code, "confidence must be within [0, 1]"));
                        }
                        if (candidate.confidence().stripTrailingZeros().scale() > 2) {
                            throw validationFailed("candidate confidence has too many decimals",
                                    Map.of(code, "confidence must have at most 2 decimal places"));
                        }
                    }
                    checked.add(candidate);
                }
            }
            normalized.put(code, List.copyOf(checked));
        });
        return normalized;
    }

    private static void assertKnownAttributes(String typeCode, Map<String, Object> attrs,
                                              Map<String, List<Candidate>> candidates,
                                              Map<String, AttrDef> defs) {
        Map<String, String> fields = new LinkedHashMap<>();
        for (String code : attrs.keySet()) {
            if (code == null) {
                throw invalid("attribute code is required");
            }
            if (!defs.containsKey(code)) {
                fields.putIfAbsent(code, "is not defined by CI type " + typeCode);
            }
        }
        for (String code : candidates.keySet()) {
            if (!defs.containsKey(code)) {
                fields.putIfAbsent(code, "is not defined by CI type " + typeCode);
            }
        }
        if (!fields.isEmpty()) {
            Map<String, Object> details = new LinkedHashMap<>();
            details.put("typeCode", typeCode);
            details.put("fields", fields);
            throw new CmdbException(ErrorCode.VALIDATION_FAILED,
                    "CI attributes violate the meta model of type " + typeCode, details);
        }
    }

    private static Map<String, String> tagChanges(Map<String, String> tags,
                                                  Map<String, String> previousTags) {
        Map<String, String> changes = new LinkedHashMap<>();
        tags.forEach((rawKey, rawValue) -> {
            String key = requireText(rawKey, "tag key");
            checkMaxLength(key, "tag key", MAX_TAG_KEY);
            String value = trimToNull(rawValue);
            checkMaxLength(value, "tag value", MAX_TAG_VALUE);
            String previous = previousTags.get(key);
            if (value == null) {
                if (previous != null) {
                    changes.put(key, null);
                }
            } else if (!value.equals(previous)) {
                changes.put(key, value);
            }
        });
        return changes;
    }

    private static Set<String> attributeCodes(Map<String, Object> attrs,
                                              Map<String, List<Candidate>> candidates) {
        Set<String> codes = new TreeSet<>();
        for (String code : attrs.keySet()) {
            if (code == null) {
                throw invalid("attribute code is required");
            }
            codes.add(code);
        }
        codes.addAll(candidates.keySet());
        return codes;
    }

    private static Map<String, AttrDef> indexAttrs(List<AttrDef> attrs) {
        Map<String, AttrDef> byCode = new TreeMap<>();
        for (AttrDef attr : attrs) {
            byCode.put(attr.code(), attr);
        }
        return byCode;
    }

    // ------------------------------------------------------------------
    // Side effects
    // ------------------------------------------------------------------

    private void applyLocks(UUID ciId, List<String> lockAttrs, String operator, Instant now) {
        for (String attrCode : lockAttrs) {
            lockMapper.lock(new CiLock(ciId, attrCode, operator, now, null));
        }
    }

    private void persistObservations(List<CiAttrVersion> observations) {
        for (CiAttrVersion observation : observations) {
            attrVersionMapper.insert(observation);
        }
    }

    private void emitOutbox(UUID ciId, long version, String eventType,
                            List<CiWriteResult.Change> changes,
                            List<CiWriteResult.LockChange> lockChanges, String source,
                            String typeCode, Ci ci, Instant now) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("ciId", ciId.toString());
        payload.put("version", version);
        // Node projection fields: the graph projector must not have to read PG
        // per event, and the payload carries the state of *this* version so a
        // delayed older event can be rejected by the graph's version guard.
        payload.put("type", typeCode);
        payload.put("name", ci.name());
        payload.put("status", ci.status());
        payload.put("env", ci.env());
        payload.put("updatedAt", ci.updatedAt() == null ? now.toString() : ci.updatedAt().toString());
        List<Map<String, Object>> changeJson = new ArrayList<>(changes.size());
        for (CiWriteResult.Change change : changes) {
            changeJson.add(change.toJson());
        }
        payload.put("changes", changeJson);
        if (lockChanges != null) {
            // Review NB1: the lock delta is part of the durable ci.updated payload.
            List<Map<String, Object>> lockJson = new ArrayList<>(lockChanges.size());
            for (CiWriteResult.LockChange lockChange : lockChanges) {
                lockJson.add(lockChange.toJson());
            }
            payload.put("locks", lockJson);
        }
        payload.put("source", source);
        outboxMapper.insert(OutboxEvent.ciEvent(ciId, Ci.DEFAULT_TENANT, eventType, payload, now));
    }

    private static List<CiWriteResult.LockChange> lockChanges(Set<String> before,
                                                              Set<String> after) {
        List<CiWriteResult.LockChange> changes = new ArrayList<>();
        for (String code : after) {
            if (!before.contains(code)) {
                changes.add(new CiWriteResult.LockChange(code, CiWriteResult.LockChange.ADD));
            }
        }
        for (String code : before) {
            if (!after.contains(code)) {
                changes.add(new CiWriteResult.LockChange(code, CiWriteResult.LockChange.REMOVE));
            }
        }
        return changes;
    }

    private static AuditEntry skipAudit(String operator, UUID ciId, String source,
                                        List<String> skippedLocked, Set<String> lockedAttrs,
                                        CiWriteCommand cmd, String requestId) {
        Map<String, Object> attempted = new LinkedHashMap<>();
        for (String code : skippedLocked) {
            attempted.put(code, attemptedValue(code, cmd));
        }
        Map<String, Object> before = new LinkedHashMap<>();
        before.put("source", source);
        before.put("skippedLocked", List.copyOf(skippedLocked));
        before.put("attempted", attempted);
        Map<String, Object> after = new LinkedHashMap<>();
        after.put("source", source);
        after.put("skippedLocked", List.copyOf(skippedLocked));
        after.put("lockedAttrs", List.copyOf(lockedAttrs));
        return new AuditEntry(operator, AUDIT_SKIP_LOCKED, "ci", ciId.toString(),
                Values.toJson(before), Values.toJson(after), requestId);
    }

    private static Object attemptedValue(String code, CiWriteCommand cmd) {
        return switch (code) {
            case "name" -> cmd.name();
            case "status" -> cmd.status();
            case "env" -> cmd.env();
            case "owner_id" -> cmd.ownerId();
            case "org_unit_id" -> cmd.orgUnitId();
            default -> cmd.attrs().get(code);
        };
    }

    private static AuditEntry lockAudit(String operator, UUID ciId, String source,
                                        Set<String> before, Set<String> after, String requestId) {
        Map<String, Object> beforeJson = new LinkedHashMap<>();
        beforeJson.put("source", source);
        beforeJson.put("lockedAttrs", List.copyOf(before));
        Map<String, Object> afterJson = new LinkedHashMap<>();
        afterJson.put("source", source);
        afterJson.put("lockedAttrs", List.copyOf(after));
        return new AuditEntry(operator, AUDIT_LOCK, "ci", ciId.toString(),
                Values.toJson(beforeJson), Values.toJson(afterJson), requestId);
    }

    /** FR-SEC-04: one audit entry per committed CI create/update with full snapshots. */
    private static AuditEntry changeAudit(String operator, String action, UUID ciId,
                                          Map<String, Object> before, Map<String, Object> after,
                                          String requestId) {
        return new AuditEntry(operator, action, "ci", ciId.toString(),
                before == null ? null : Values.toJson(before), Values.toJson(after), requestId);
    }

    /**
     * Registers the audit entries for after-commit delivery when a transaction is
     * active, so a rolled-back write leaves no audit trail (review N5). Every sink
     * receives every entry (fan-out, review NB3); a sink failure is logged at
     * ERROR and never fails the data write.
     */
    private void flushAudits(List<AuditEntry> audits) {
        if (audits.isEmpty()) {
            return;
        }
        List<AuditSink> sinks = auditSinks.orderedStream().toList();
        if (sinks.isEmpty()) {
            return;
        }
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    recordSafely(sinks, audits);
                }
            });
        } else {
            recordSafely(sinks, audits);
        }
    }

    private static void recordSafely(List<AuditSink> sinks, List<AuditEntry> audits) {
        for (AuditEntry entry : audits) {
            for (AuditSink sink : sinks) {
                try {
                    sink.record(entry);
                } catch (RuntimeException e) {
                    // Review NB2: the caller transaction is already committed here,
                    // so a lost audit entry must at least be diagnosable.
                    LOG.log(System.Logger.Level.ERROR,
                            "Audit sink failed to record action=" + entry.action()
                                    + " objectId=" + entry.objectId()
                                    + "; the audit entry is lost (the write transaction is already committed)",
                            e);
                }
            }
        }
    }

    // ------------------------------------------------------------------
    // Helpers
    // ------------------------------------------------------------------

    private record CoreValues(String name, String status, String env, Long ownerId, Long orgUnitId) {
    }

    private record ResolvedAttr(Object value, String source, BigDecimal confidence) {
    }

    private static String requireText(String value, String field) {
        String normalized = trimToNull(value);
        if (normalized == null) {
            throw invalid(field + " is required");
        }
        return normalized;
    }

    private static void checkMaxLength(String value, String field, int maxLength) {
        if (value != null && value.length() > maxLength) {
            throw invalid(field + " must be at most " + maxLength + " characters (was "
                    + value.length() + ")");
        }
    }

    private static String trimToNull(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    private static CmdbException invalid(String message) {
        return new CmdbException(ErrorCode.INVALID_REQUEST, message);
    }

    private static CmdbException validationFailed(String message, Map<String, String> fields) {
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("fields", fields);
        return new CmdbException(ErrorCode.VALIDATION_FAILED, message, details);
    }

    private static CmdbException duplicateUniqueKey(String uniqueKey) {
        return new CmdbException(ErrorCode.DUPLICATE, "CI unique key already exists: " + uniqueKey,
                Map.of("uniqueKey", uniqueKey));
    }

    private static CmdbException preconditionFailed(UUID ciId, long expectedVersion,
                                                    long actualVersion) {
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("ciId", ciId.toString());
        details.put("expectedVersion", expectedVersion);
        details.put("actualVersion", actualVersion);
        return new CmdbException(ErrorCode.PRECONDITION_FAILED,
                "CI " + ciId + " version mismatch: expected " + expectedVersion
                        + ", actual " + actualVersion, details);
    }
}