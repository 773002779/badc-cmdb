package com.acme.cmdb.core.app;

import com.acme.cmdb.common.error.CmdbException;
import com.acme.cmdb.common.error.ErrorCode;
import com.acme.cmdb.core.domain.Ci;
import com.acme.cmdb.core.domain.OutboxEvent;
import com.acme.cmdb.core.domain.Relation;
import com.acme.cmdb.core.domain.RelationHistory;
import com.acme.cmdb.core.domain.UuidV7;
import com.acme.cmdb.core.domain.Values;
import com.acme.cmdb.core.infra.CiMapper;
import com.acme.cmdb.core.infra.OutboxMapper;
import com.acme.cmdb.core.infra.RelationHistoryMapper;
import com.acme.cmdb.core.infra.RelationMapper;
import com.acme.cmdb.model.app.ModelService;
import com.acme.cmdb.model.domain.RelType;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/**
 * Write path of relation instances (M1 Task 5).
 *
 * <p>Rules: the relation type must exist; both endpoints must be live CIs; when
 * the relation type constrains {@code src_type_id}/{@code dst_type_id} the CI
 * types must match ({@code CMDB-4220}); an active duplicate
 * {@code (type, src, dst)} is {@code CMDB-4091}; expiry is soft
 * ({@code valid_to}) so the pair can be re-created later. Every mutation writes
 * {@code relation_history} and one outbox event in the same transaction.</p>
 */
@Service
public class RelationService {

    private static final Set<String> SOURCES = Set.of("cloud_api", "agent", "manual", "import", "api");
    private static final BigDecimal MAX_CONFIDENCE = BigDecimal.ONE;
    private static final int MAX_OPERATOR = 128;
    private static final int MAX_REQUEST_ID = 64;

    private final ModelService modelService;
    private final CiMapper ciMapper;
    private final RelationMapper relationMapper;
    private final RelationHistoryMapper historyMapper;
    private final OutboxMapper outboxMapper;

    public RelationService(ModelService modelService, CiMapper ciMapper,
                           RelationMapper relationMapper, RelationHistoryMapper historyMapper,
                           OutboxMapper outboxMapper) {
        this.modelService = modelService;
        this.ciMapper = ciMapper;
        this.relationMapper = relationMapper;
        this.historyMapper = historyMapper;
        this.outboxMapper = outboxMapper;
    }

    @Transactional
    public Relation create(CreateRelationCmd cmd) {
        Objects.requireNonNull(cmd, "cmd");
        String typeCode = requireText(cmd.typeCode(), "typeCode");
        RelType relType = modelService.getRelType(typeCode);
        String source = requireSource(cmd.source());
        String operator = normalizeOperator(cmd.operator(), source);
        String requestId = normalizeRequestId(cmd.requestId());
        BigDecimal confidence = normalizeConfidence(cmd.confidence());
        Map<String, Object> props = normalizeProps(cmd.props());
        UUID srcId = requireId(cmd.srcId(), "srcId");
        UUID dstId = requireId(cmd.dstId(), "dstId");

        Ci src = ciMapper.findById(srcId).orElseThrow(() -> new CmdbException(
                ErrorCode.NOT_FOUND, "Source CI not found: " + srcId));
        Ci dst = ciMapper.findById(dstId).orElseThrow(() -> new CmdbException(
                ErrorCode.NOT_FOUND, "Destination CI not found: " + dstId));
        assertEndpointType(relType, src, dst);

        Instant now = Instant.now();
        Relation relation = new Relation(UuidV7.generate(), Ci.DEFAULT_TENANT, relType.id(),
                srcId, dstId, source, confidence, props, now, null, operator, now);
        try {
            relationMapper.insert(relation);
        } catch (DuplicateKeyException e) {
            throw new CmdbException(ErrorCode.DUPLICATE,
                    "Active relation already exists: " + typeCode + " " + srcId + " -> " + dstId);
        }

        Map<String, Object> snapshot = relation.snapshot(relType.code());
        historyMapper.insert(RelationHistory.of(relation.id(), RelationHistory.CREATE, null,
                snapshot, operator, now));
        outboxMapper.insert(OutboxEvent.relationEvent(relation.id(),
                OutboxEvent.EVENT_RELATION_CREATED, payload(relation, relType.code()), now));
        return relation;
    }

    /**
     * Soft-expires an active relation and emits {@code relation.expired}.
     *
     * @throws CmdbException {@code CMDB-4040} when unknown and {@code CMDB-4090}
     *                       when it is already expired
     */
    @Transactional
    public Relation expire(UUID relationId, String operator, String requestId) {
        Objects.requireNonNull(relationId, "relationId");
        Relation relation = relationMapper.findById(relationId).orElseThrow(() ->
                new CmdbException(ErrorCode.NOT_FOUND, "Relation not found: " + relationId));
        if (!relation.active()) {
            throw new CmdbException(ErrorCode.CONFLICT,
                    "Relation already expired: " + relationId);
        }
        Instant now = Instant.now();
        if (relationMapper.expire(relationId, now) == 0) {
            throw new CmdbException(ErrorCode.CONFLICT,
                    "Relation was expired concurrently: " + relationId);
        }
        String typeCode = relTypeCode(relation.typeId());
        Relation expired = new Relation(relation.id(), relation.tenantId(), relation.typeId(),
                relation.srcId(), relation.dstId(), relation.source(), relation.confidence(),
                relation.props(), relation.validFrom(), now, relation.createdBy(),
                relation.createdAt());
        String op = normalizeOperator(operator, relation.source());
        String req = normalizeRequestId(requestId);
        historyMapper.insert(RelationHistory.of(relationId, RelationHistory.EXPIRE,
                relation.snapshot(typeCode), expired.snapshot(typeCode), op, now));
        outboxMapper.insert(OutboxEvent.relationEvent(relationId,
                OutboxEvent.EVENT_RELATION_EXPIRED, payload(expired, typeCode), now));
        return expired;
    }

    @Transactional(readOnly = true)
    public Relation get(UUID relationId) {
        return relationMapper.findById(relationId).orElseThrow(() ->
                new CmdbException(ErrorCode.NOT_FOUND, "Relation not found: " + relationId));
    }

    /** Active relations of a CI, optionally only the outgoing ones. */
    @Transactional(readOnly = true)
    public List<Relation> activeByCi(UUID ciId, boolean outgoing) {
        Objects.requireNonNull(ciId, "ciId");
        return relationMapper.findActiveByCi(requireId(ciId, "ciId"), outgoing);
    }

    /** All active relations; the graph rebuild uses this as its source of truth. */
    @Transactional(readOnly = true)
    public List<Relation> allActive() {
        return relationMapper.findAllActive();
    }

    // ------------------------------------------------------------------
    // Helpers
    // ------------------------------------------------------------------

    private void assertEndpointType(RelType relType, Ci src, Ci dst) {
        if (relType.srcTypeId() != null && relType.srcTypeId() != src.typeId()) {
            throw new CmdbException(ErrorCode.VALIDATION_FAILED,
                    "Relation " + relType.code() + " requires src type id "
                            + relType.srcTypeId() + ", but CI " + src.id() + " has " + src.typeId());
        }
        if (relType.dstTypeId() != null && relType.dstTypeId() != dst.typeId()) {
            throw new CmdbException(ErrorCode.VALIDATION_FAILED,
                    "Relation " + relType.code() + " requires dst type id "
                            + relType.dstTypeId() + ", but CI " + dst.id() + " has " + dst.typeId());
        }
    }

    private String relTypeCode(long typeId) {
        return typeCodeOf(typeId);
    }

    /** Relation type code by id; {@code UNKNOWN} when the type disappeared. */
    public String typeCodeOf(long typeId) {
        return modelService.listRelTypes().stream()
                .filter(type -> type.id() == typeId)
                .map(RelType::code)
                .findFirst()
                .orElse("UNKNOWN");
    }

    private static Map<String, Object> payload(Relation relation, String typeCode) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("relationId", relation.id().toString());
        payload.put("type", typeCode);
        payload.put("srcId", relation.srcId().toString());
        payload.put("dstId", relation.dstId().toString());
        payload.put("source", relation.source());
        payload.put("confidence", relation.confidence());
        payload.put("props", new LinkedHashMap<>(relation.props()));
        payload.put("validFrom", relation.validFrom().toString());
        if (relation.validTo() != null) {
            payload.put("validTo", relation.validTo().toString());
        }
        return payload;
    }

    private static String requireText(String value, String field) {
        if (value == null || value.trim().isEmpty()) {
            throw new CmdbException(ErrorCode.INVALID_REQUEST, field + " is required");
        }
        return value.trim();
    }

    private static String requireSource(String source) {
        String normalized = source == null ? null : source.trim().toLowerCase(Locale.ROOT);
        if (normalized == null || normalized.isEmpty()) {
            throw new CmdbException(ErrorCode.INVALID_REQUEST, "source is required");
        }
        if (!SOURCES.contains(normalized)) {
            throw new CmdbException(ErrorCode.INVALID_REQUEST,
                    "source must be one of " + SOURCES + ": " + source);
        }
        return normalized;
    }

    private static String normalizeOperator(String operator, String source) {
        String normalized = operator == null ? null : operator.trim();
        if (normalized != null && normalized.length() > MAX_OPERATOR) {
            throw new CmdbException(ErrorCode.INVALID_REQUEST,
                    "operator must be at most " + MAX_OPERATOR + " characters");
        }
        return normalized == null || normalized.isEmpty() ? source : normalized;
    }

    private static String normalizeRequestId(String requestId) {
        String normalized = requestId == null ? null : requestId.trim();
        if (normalized != null && normalized.length() > MAX_REQUEST_ID) {
            throw new CmdbException(ErrorCode.INVALID_REQUEST,
                    "requestId must be at most " + MAX_REQUEST_ID + " characters");
        }
        return normalized == null || normalized.isEmpty() ? null : normalized;
    }

    private static BigDecimal normalizeConfidence(BigDecimal confidence) {
        if (confidence == null) {
            return BigDecimal.ONE;
        }
        if (confidence.signum() < 0 || confidence.compareTo(MAX_CONFIDENCE) > 0) {
            throw new CmdbException(ErrorCode.INVALID_REQUEST,
                    "confidence must be within [0, 1]: " + confidence);
        }
        if (confidence.stripTrailingZeros().scale() > 2) {
            throw new CmdbException(ErrorCode.INVALID_REQUEST,
                    "confidence must have at most 2 decimal places: " + confidence);
        }
        return confidence;
    }

    private static Map<String, Object> normalizeProps(Map<String, Object> props) {
        if (props == null || props.isEmpty()) {
            return Map.of();
        }
        // Fail early with a client error instead of a 500 from the JSONB binding.
        try {
            Values.toJson(props);
        } catch (RuntimeException e) {
            throw new CmdbException(ErrorCode.INVALID_REQUEST, "props must be JSON-serializable");
        }
        return new LinkedHashMap<>(props);
    }

    private static UUID requireId(UUID id, String field) {
        if (id == null) {
            throw new CmdbException(ErrorCode.INVALID_REQUEST, field + " is required");
        }
        return id;
    }
}