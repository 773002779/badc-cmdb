package com.acme.cmdb.core.app;

import com.acme.cmdb.common.error.CmdbException;
import com.acme.cmdb.common.error.ErrorCode;
import com.acme.cmdb.core.domain.Candidate;
import com.acme.cmdb.core.domain.Ci;
import com.acme.cmdb.core.domain.CiAttrVersion;
import com.acme.cmdb.core.domain.CiHistory;
import com.acme.cmdb.core.domain.CiLock;
import com.acme.cmdb.core.domain.CiTag;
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
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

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
 *       unknown type, {@code CMDB-4220} from {@link ModelService#validate});</li>
 *   <li>lookup of the CI by {@code (type_id, unique_key)};</li>
 *   <li>field-level authority arbitration per attribute
 *       ({@link AuthorityResolver}) including {@code ci_lock} handling and
 *       {@code reconcile_conflict} creation;</li>
 *   <li>persistence of {@code ci}, {@code ci_attr_version} (changed attributes
 *       only), {@code ci_tag}, {@code ci_history}, {@code ci_lock} and one
 *       {@code outbox_event} row - all within the same transaction.</li>
 * </ol>
 *
 * <p>Idempotency: a write that produces no attribute/tag/name change does not
 * bump {@code version}, does not add history/attribute-history rows and does not
 * emit an outbox event. A duplicate {@code unique_key} on insert maps to
 * {@code CMDB-4091}; an optimistic-lock mismatch on update maps to
 * {@code CMDB-4120}.</p>
 */
@Service
public class CiWriteService {

    private static final Set<String> SOURCES = Set.of("cloud_api", "agent", "manual", "import", "api");
    private static final String MANUAL = "manual";

    private static final int MAX_NAME = 256;
    private static final int MAX_OPERATOR = 128;
    private static final int MAX_ATTR_CODE = 64;
    private static final int MAX_TAG_KEY = 64;
    private static final int MAX_TAG_VALUE = 256;
    private static final BigDecimal MAX_CONFIDENCE = new BigDecimal("9.99");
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

    public CiWriteService(ModelService modelService, UniqueKeyBuilder uniqueKeyBuilder,
                          AuthorityResolver authorityResolver, CiMapper ciMapper,
                          CiAttrVersionMapper attrVersionMapper, CiHistoryMapper historyMapper,
                          CiTagMapper tagMapper, CiLockMapper lockMapper,
                          ReconcileConflictMapper conflictMapper, OutboxMapper outboxMapper) {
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
    }

    @Transactional
    public CiWriteResult write(CiWriteCommand cmd) {
        Objects.requireNonNull(cmd, "cmd");
        String source = requireSource(cmd.source());
        String typeCode = requireText(cmd.typeCode(), "typeCode");
        String operator = normalizeOperator(cmd.operator(), source);
        Long expectedVersion = validateExpectedVersion(cmd.expectedVersion());
        List<String> lockAttrs = normalizeLockAttrs(cmd.lockAttrs(), source);
        Map<String, List<Candidate>> explicitCandidates = validateCandidates(cmd.candidates());

        CiType type = modelService.getType(typeCode);
        String uniqueKey = uniqueKeyBuilder.normalize(requireText(cmd.uniqueKey(), "uniqueKey"));
        Instant now = Instant.now();

        Ci existing = ciMapper.findByTypeIdAndUniqueKey(type.id(), uniqueKey).orElse(null);
        if (existing != null && expectedVersion != null && expectedVersion != existing.version()) {
            throw preconditionFailed(existing.id(), expectedVersion, existing.version());
        }
        UUID ciId = existing == null ? UuidV7.generate() : existing.id();
        Map<String, AttrDef> attrDefs = indexAttrs(modelService.attrsOf(type.id()));
        Set<String> lockedAttrCodes = existing == null ? Set.of() : lockMapper.findAttrCodes(existing.id());

        Map<String, Object> previousAttrs = existing == null ? Map.of() : existing.attrs();
        Map<String, CiAttrVersion> provenance = existing == null
                ? Map.of() : attrVersionMapper.findLatestByCi(existing.id());

        List<String> skippedLocked = new ArrayList<>();
        List<String> conflicts = new ArrayList<>();
        Map<String, Object> resolvedValues = new LinkedHashMap<>();
        Map<String, ResolvedAttr> resolvedProvenance = new LinkedHashMap<>();

        for (String attrCode : attributeCodes(cmd.attrs(), explicitCandidates)) {
            validateAttrCode(attrCode);
            if (lockedAttrCodes.contains(attrCode) && !MANUAL.equals(source)) {
                skippedLocked.add(attrCode);
                continue;
            }
            List<Candidate> candidates = new ArrayList<>();
            List<Candidate> explicit = explicitCandidates.get(attrCode);
            if (explicit != null) {
                candidates.addAll(explicit);
            }
            if (cmd.attrs().containsKey(attrCode)) {
                candidates.add(new Candidate(source, cmd.attrs().get(attrCode),
                        Candidate.DEFAULT_CONFIDENCE, now));
            }
            if (existing != null) {
                CiAttrVersion last = provenance.get(attrCode);
                if (last != null) {
                    candidates.add(new Candidate(last.source(), last.value(), last.confidence(),
                            last.changedAt()));
                } else if (previousAttrs.containsKey(attrCode)) {
                    candidates.add(new Candidate(existing.source(), previousAttrs.get(attrCode),
                            existing.confidence(), existing.updatedAt()));
                }
            }
            if (candidates.isEmpty()) {
                continue;
            }

            AttrDef definition = attrDefs.get(attrCode);
            ResolveResult resolved = authorityResolver.resolve(attrCode, candidates,
                    definition == null ? null : definition.authority());
            if (resolved.conflict()) {
                conflicts.add(attrCode);
                conflictMapper.insert(ReconcileConflict.open(ciId, attrCode, resolved.candidates(), now));
                continue; // keep the stored value untouched
            }
            Object value = resolved.value();
            Object previous = previousAttrs.get(attrCode);
            if (existing == null && value == null) {
                continue;
            }
            if (existing != null && Values.sameValue(previous, value)) {
                continue;
            }
            resolvedValues.put(attrCode, value);
            resolvedProvenance.put(attrCode, new ResolvedAttr(value, resolved.source(),
                    resolved.confidence()));
        }

        String name = resolveName(cmd.name(), existing);
        Map<String, String> previousTags = existing == null ? Map.of() : tagMapper.findByCi(ciId);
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

        List<CiWriteResult.Change> changes = new ArrayList<>();
        if (existing != null && !Objects.equals(name, existing.name())) {
            changes.add(new CiWriteResult.Change("name", existing.name(), name));
        }
        resolvedValues.forEach((attrCode, value) ->
                changes.add(new CiWriteResult.Change("attrs." + attrCode,
                        previousAttrs.get(attrCode), value)));
        tagChanges.forEach((key, value) ->
                changes.add(new CiWriteResult.Change("tags." + key, previousTags.get(key), value)));

        if (existing != null && changes.isEmpty()) {
            applyLocks(ciId, lockAttrs, operator, now);
            return new CiWriteResult(ciId, false, existing.version(), skippedLocked, conflicts,
                    List.of());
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
            return create(ciId, type, typeCode, uniqueKey, name, source, operator,
                    effectiveAttrs, effectiveTags, resolvedProvenance, lockAttrs,
                    skippedLocked, conflicts, now);
        }
        return update(existing, typeCode, name, source, operator, effectiveAttrs, effectiveTags,
                previousTags, resolvedValues, resolvedProvenance, tagChanges, lockAttrs,
                skippedLocked, conflicts, changes, now);
    }

    // ------------------------------------------------------------------
    // Create / update
    // ------------------------------------------------------------------

    private CiWriteResult create(UUID ciId, CiType type, String typeCode, String uniqueKey,
                                 String name, String source, String operator,
                                 Map<String, Object> effectiveAttrs,
                                 Map<String, String> effectiveTags,
                                 Map<String, ResolvedAttr> resolvedProvenance,
                                 List<String> lockAttrs, List<String> skippedLocked,
                                 List<String> conflicts, Instant now) {
        Ci ci = new Ci(ciId, Ci.DEFAULT_TENANT, type.id(), name, uniqueKey, Ci.STATUS_IN_USE,
                null, null, null, null, INITIAL_CONFIDENCE, source, effectiveAttrs, 1L,
                null, now, now, operator, operator);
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
                    resolved.source(), resolved.confidence(), operator, now, null));
        }
        effectiveTags.forEach((key, value) -> tagMapper.upsert(new CiTag(ciId, key, value)));

        Map<String, Object> after = ci.snapshot(typeCode, effectiveTags);
        historyMapper.insert(CiHistory.of(ciId, CiHistory.CREATE, null, after, operator, source,
                null, now));

        List<CiWriteResult.Change> eventChanges = new ArrayList<>();
        eventChanges.add(new CiWriteResult.Change("name", null, name));
        effectiveAttrs.forEach((attrCode, value) ->
                eventChanges.add(new CiWriteResult.Change("attrs." + attrCode, null, value)));
        effectiveTags.forEach((key, value) ->
                eventChanges.add(new CiWriteResult.Change("tags." + key, null, value)));
        emitOutbox(ciId, 1L, OutboxEvent.EVENT_CI_CREATED, eventChanges, source, now);

        applyLocks(ciId, lockAttrs, operator, now);
        return new CiWriteResult(ciId, true, 1L, skippedLocked, conflicts, eventChanges);
    }

    private CiWriteResult update(Ci existing, String typeCode, String name, String source,
                                 String operator, Map<String, Object> effectiveAttrs,
                                 Map<String, String> effectiveTags,
                                 Map<String, String> previousTags,
                                 Map<String, Object> resolvedValues,
                                 Map<String, ResolvedAttr> resolvedProvenance,
                                 Map<String, String> tagChanges, List<String> lockAttrs,
                                 List<String> skippedLocked, List<String> conflicts,
                                 List<CiWriteResult.Change> changes, Instant now) {
        long newVersion = existing.version() + 1;
        Ci updated = existing.changed(name, effectiveAttrs, newVersion, now, operator);
        int affected = ciMapper.update(updated, existing.version());
        if (affected == 0) {
            throw preconditionFailed(existing.id(), existing.version(), -1);
        }

        for (Map.Entry<String, Object> entry : resolvedValues.entrySet()) {
            ResolvedAttr resolved = resolvedProvenance.get(entry.getKey());
            attrVersionMapper.insert(CiAttrVersion.of(existing.id(), entry.getKey(),
                    entry.getValue(), resolved.source(), resolved.confidence(), operator, now,
                    null));
        }
        tagChanges.forEach((key, value) -> {
            if (value == null) {
                tagMapper.delete(existing.id(), key);
            } else {
                tagMapper.upsert(new CiTag(existing.id(), key, value));
            }
        });

        Map<String, Object> before = existing.snapshot(typeCode, previousTags);
        Map<String, Object> after = updated.snapshot(typeCode, effectiveTags);
        historyMapper.insert(CiHistory.of(existing.id(), CiHistory.UPDATE, before, after, operator,
                source, null, now));
        emitOutbox(existing.id(), newVersion, OutboxEvent.EVENT_CI_UPDATED, changes, source, now);

        applyLocks(existing.id(), lockAttrs, operator, now);
        return new CiWriteResult(existing.id(), false, newVersion, skippedLocked, conflicts,
                changes);
    }

    // ------------------------------------------------------------------
    // Command validation / normalization
    // ------------------------------------------------------------------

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
                            throw invalid("candidate confidence must be within [0, 9.99]: "
                                    + candidate.confidence());
                        }
                        if (candidate.confidence().stripTrailingZeros().scale() > 2) {
                            throw invalid("candidate confidence must have at most 2 decimal places: "
                                    + candidate.confidence());
                        }
                    }
                    checked.add(candidate);
                }
            }
            normalized.put(code, List.copyOf(checked));
        });
        return normalized;
    }

    private static String resolveName(String name, Ci existing) {
        String normalized = trimToNull(name);
        checkMaxLength(normalized, "name", MAX_NAME);
        if (existing == null && normalized == null) {
            throw invalid("name is required");
        }
        return normalized == null ? existing.name() : normalized;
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
        if (attrs != null) {
            for (String code : attrs.keySet()) {
                if (code == null) {
                    throw invalid("attribute code is required");
                }
                codes.add(code);
            }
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

    private static void validateAttrCode(String attrCode) {
        String code = requireText(attrCode, "attribute code");
        checkMaxLength(code, "attribute code", MAX_ATTR_CODE);
        if (!code.equals(attrCode)) {
            throw invalid("attribute code must not be blank or padded: '" + attrCode + "'");
        }
    }

    // ------------------------------------------------------------------
    // Side effects
    // ------------------------------------------------------------------

    private void applyLocks(UUID ciId, List<String> lockAttrs, String operator, Instant now) {
        if (lockAttrs.isEmpty()) {
            return;
        }
        for (String attrCode : lockAttrs) {
            lockMapper.lock(new CiLock(ciId, attrCode, operator, now, null));
        }
    }

    private void emitOutbox(UUID ciId, long version, String eventType,
                            List<CiWriteResult.Change> changes, String source, Instant now) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("ciId", ciId.toString());
        payload.put("version", version);
        List<Map<String, Object>> changeJson = new ArrayList<>(changes.size());
        for (CiWriteResult.Change change : changes) {
            changeJson.add(change.toJson());
        }
        payload.put("changes", changeJson);
        payload.put("source", source);
        outboxMapper.insert(OutboxEvent.ciEvent(ciId, eventType, payload, now));
    }

    // ------------------------------------------------------------------
    // Helpers
    // ------------------------------------------------------------------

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

    private static CmdbException duplicateUniqueKey(String uniqueKey) {
        return new CmdbException(ErrorCode.DUPLICATE, "CI unique key already exists: " + uniqueKey,
                Map.of("uniqueKey", uniqueKey));
    }

    private static CmdbException preconditionFailed(UUID ciId, long expectedVersion,
                                                    long actualVersion) {
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("ciId", ciId.toString());
        details.put("expectedVersion", expectedVersion);
        if (actualVersion >= 0) {
            details.put("actualVersion", actualVersion);
        }
        return new CmdbException(ErrorCode.PRECONDITION_FAILED,
                "CI " + ciId + " version mismatch: expected " + expectedVersion
                        + (actualVersion >= 0 ? ", actual " + actualVersion : ""), details);
    }
}