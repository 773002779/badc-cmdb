package com.acme.cmdb.model.app;

import com.acme.cmdb.common.audit.Audited;
import com.acme.cmdb.common.error.CmdbException;
import com.acme.cmdb.common.error.ErrorCode;
import com.acme.cmdb.model.domain.AttrDef;
import com.acme.cmdb.model.domain.CiType;
import com.acme.cmdb.model.domain.RelType;
import com.acme.cmdb.model.infra.AttrDefMapper;
import com.acme.cmdb.model.infra.CiTypeMapper;
import com.acme.cmdb.model.infra.RelTypeMapper;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.DateTimeException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;

/**
 * Application service of the configurable meta model.
 *
 * <p>Responsibilities:</p>
 * <ul>
 *   <li>create CI types (with optional single inheritance) and relation types;</li>
 *   <li>resolve the effective attribute set of a type by walking the inheritance
 *       chain (a child re-declaring an attribute code overrides the parent);</li>
 *   <li>validate a CI attribute payload against that effective attribute set
 *       (required, data type, enum membership, regular expression) and report
 *       every violation at once as {@code CMDB-4220}.</li>
 * </ul>
 *
 * <p>Validation intentionally ignores attribute keys that are not declared by
 * the type: those are the CI core fields ({@code name}, {@code unique_key}, ...)
 * plus payloads produced by discovery, which later modules validate on their
 * own.</p>
 */
@Service
public class ModelService {

    private static final Pattern CODE_PATTERN = Pattern.compile("^[A-Za-z][A-Za-z0-9_]*$");

    private static final Set<String> DATA_TYPES = Set.of(
            AttrDef.TYPE_STRING, AttrDef.TYPE_INT, AttrDef.TYPE_DECIMAL, AttrDef.TYPE_BOOL,
            AttrDef.TYPE_DATETIME, AttrDef.TYPE_ENUM, AttrDef.TYPE_JSON);

    private static final Set<String> AUTHORITIES = Set.of("cloud_api", "agent", "manual", "import", "api");
    private static final Set<String> DIRECTIONS = Set.of("OUT", "IN", "BOTH");
    private static final Set<String> CARDINALITIES = Set.of("1:1", "1:N", "N:N");

    private static final ObjectMapper JSON = new ObjectMapper();

    private final CiTypeMapper ciTypeMapper;
    private final AttrDefMapper attrDefMapper;
    private final RelTypeMapper relTypeMapper;

    public ModelService(CiTypeMapper ciTypeMapper, AttrDefMapper attrDefMapper, RelTypeMapper relTypeMapper) {
        this.ciTypeMapper = ciTypeMapper;
        this.attrDefMapper = attrDefMapper;
        this.relTypeMapper = relTypeMapper;
    }

    // ------------------------------------------------------------------
    // CI types
    // ------------------------------------------------------------------

    /**
     * Creates a CI type and its directly declared attributes.
     *
     * @throws CmdbException {@code CMDB-4001} for an invalid definition,
     *                       {@code CMDB-4040} when the parent type does not exist,
     *                       {@code CMDB-4091} when the code is already taken
     */
    @Audited(action = "model.create_type", objectType = "ci_type")
    @Transactional
    public CiType createType(CreateTypeCmd cmd) {
        Objects.requireNonNull(cmd, "cmd");
        String code = requireText(cmd.code(), "code");
        if (!CODE_PATTERN.matcher(code).matches()) {
            throw invalid("CI type code must match " + CODE_PATTERN.pattern() + ": " + code);
        }
        checkMaxLength(code, "code", 64);
        String name = requireText(cmd.name(), "name");
        checkMaxLength(name, "name", 128);
        String icon = trimToNull(cmd.icon());
        if (icon != null) {
            checkMaxLength(icon, "icon", 64);
        }
        if (ciTypeMapper.existsByCode(code)) {
            throw duplicateType(code);
        }

        CiType parent = null;
        Long parentId = null;
        int level = 1;
        String parentCode = trimToNull(cmd.parentCode());
        if (parentCode != null) {
            parent = ciTypeMapper.findByCode(parentCode)
                    .orElseThrow(() -> new CmdbException(ErrorCode.NOT_FOUND,
                            "Parent CI type not found: " + parentCode));
            parentId = parent.id();
            level = parent.level() + 1;
        }

        // Validate attributes before touching the database so a bad definition
        // never leaves a half-created type behind.
        List<AttrDef> prepared = prepareAttrs(0L, code, cmd.attrs());
        if (parent != null) {
            assertRequiredNotRelaxed(parent, prepared);
        }

        long id;
        try {
            id = ciTypeMapper.insert(new CiType(null, code, name, parentId, level, true, 1,
                    icon, trimToNull(cmd.description())));
        } catch (DuplicateKeyException e) {
            throw duplicateType(code);
        }
        for (AttrDef attr : prepared) {
            attrDefMapper.insert(attr.withCiTypeId(id));
        }
        return ciTypeMapper.findById(id)
                .orElseThrow(() -> new CmdbException(ErrorCode.INTERNAL_ERROR,
                        "CI type disappeared after insert: " + code));
    }

    public List<CiType> listTypes() {
        return ciTypeMapper.findAll();
    }

    /**
     * @throws CmdbException {@code CMDB-4040} when the type does not exist
     */
    public CiType getType(String code) {
        String typeCode = requireText(code, "typeCode");
        return ciTypeMapper.findByCode(typeCode)
                .orElseThrow(() -> new CmdbException(ErrorCode.NOT_FOUND, "CI type not found: " + typeCode));
    }

    /**
     * Returns the effective attributes of a type: the union of its whole
     * inheritance chain where a child definition overrides the parent one with
     * the same code. Sorted by {@code sort_no} then {@code code}.
     *
     * @throws CmdbException {@code CMDB-4040} when the type does not exist
     */
    public List<AttrDef> attrsOf(long typeId) {
        CiType type = ciTypeMapper.findById(typeId)
                .orElseThrow(() -> new CmdbException(ErrorCode.NOT_FOUND, "CI type not found: " + typeId));
        return effectiveAttrs(type);
    }

    // ------------------------------------------------------------------
    // Relation types
    // ------------------------------------------------------------------

    /**
     * @throws CmdbException {@code CMDB-4001} for an invalid definition,
     *                       {@code CMDB-4040} when a referenced CI type does not exist,
     *                       {@code CMDB-4091} when the code is already taken
     */
    @Audited(action = "model.create_rel_type", objectType = "rel_type")
    @Transactional
    public RelType createRelType(CreateRelTypeCmd cmd) {
        Objects.requireNonNull(cmd, "cmd");
        String code = requireText(cmd.code(), "code");
        if (!CODE_PATTERN.matcher(code).matches()) {
            throw invalid("Relation type code must match " + CODE_PATTERN.pattern() + ": " + code);
        }
        checkMaxLength(code, "code", 64);
        String name = requireText(cmd.name(), "name");
        checkMaxLength(name, "name", 128);
        if (relTypeMapper.existsByCode(code)) {
            throw duplicateRelType(code);
        }

        Long srcTypeId = resolveTypeId(cmd.srcTypeCode(), "srcTypeCode");
        Long dstTypeId = resolveTypeId(cmd.dstTypeCode(), "dstTypeCode");

        String direction = trimToNull(cmd.direction()) == null
                ? "OUT" : cmd.direction().trim().toUpperCase();
        if (!DIRECTIONS.contains(direction)) {
            throw invalid("direction must be one of " + DIRECTIONS + ": " + cmd.direction());
        }
        String cardinality = trimToNull(cmd.cardinality()) == null
                ? "N:N" : cmd.cardinality().trim().toUpperCase();
        if (!CARDINALITIES.contains(cardinality)) {
            throw invalid("cardinality must be one of " + CARDINALITIES + ": " + cmd.cardinality());
        }
        boolean impactEdge = cmd.impactEdge() == null || cmd.impactEdge();
        BigDecimal weight = cmd.weight() == null ? BigDecimal.ONE : cmd.weight();
        if (weight.signum() < 0 || weight.compareTo(BigDecimal.valueOf(100)) >= 0) {
            throw invalid("weight must be within [0, 100): " + weight);
        }
        if (weight.stripTrailingZeros().scale() > 2) {
            throw invalid("weight must have at most 2 decimal places: " + weight);
        }

        try {
            relTypeMapper.insert(new RelType(null, code, name, srcTypeId, dstTypeId, direction,
                    cardinality, impactEdge, weight, trimToNull(cmd.description())));
        } catch (DuplicateKeyException e) {
            throw duplicateRelType(code);
        }
        return relTypeMapper.findByCode(code)
                .orElseThrow(() -> new CmdbException(ErrorCode.INTERNAL_ERROR,
                        "Relation type disappeared after insert: " + code));
    }

    public List<RelType> listRelTypes() {
        return relTypeMapper.findAll();
    }

    /**
     * @throws CmdbException {@code CMDB-4040} when the relation type does not exist
     */
    public RelType getRelType(String code) {
        String relCode = requireText(code, "relTypeCode");
        return relTypeMapper.findByCode(relCode)
                .orElseThrow(() -> new CmdbException(ErrorCode.NOT_FOUND,
                        "Relation type not found: " + relCode));
    }

    // ------------------------------------------------------------------
    // Validation
    // ------------------------------------------------------------------

    /**
     * Validates an attribute payload against the effective attribute set of a
     * CI type.
     *
     * @throws CmdbException {@code CMDB-4040} when the type does not exist,
     *                       {@code CMDB-4220} with per-field details when at
     *                       least one attribute is invalid
     */
    public void validate(String typeCode, Map<String, ?> attrs) {
        CiType type = getType(typeCode);
        List<AttrDef> effective = effectiveAttrs(type);
        Map<String, ?> values = attrs == null ? Map.of() : attrs;

        Map<String, String> fieldErrors = new LinkedHashMap<>();
        for (AttrDef def : effective) {
            Object value = values.get(def.code());
            if (isBlank(value)) {
                if (def.required()) {
                    fieldErrors.put(def.code(), "is required");
                }
                continue;
            }
            String typeError = typeError(def, value);
            if (typeError != null) {
                fieldErrors.put(def.code(), typeError);
                continue;
            }
            String regexError = regexError(def, value);
            if (regexError != null) {
                fieldErrors.put(def.code(), regexError);
            }
        }

        if (!fieldErrors.isEmpty()) {
            Map<String, Object> details = new LinkedHashMap<>();
            details.put("typeCode", type.code());
            details.put("fields", fieldErrors);
            throw new CmdbException(ErrorCode.VALIDATION_FAILED,
                    "CI attributes violate the meta model of type " + type.code(), details);
        }
    }

    // ------------------------------------------------------------------
    // Internals
    // ------------------------------------------------------------------

    private List<AttrDef> effectiveAttrs(CiType type) {
        List<CiType> chain = new ArrayList<>();
        Set<Long> visited = new HashSet<>();
        CiType current = type;
        while (current != null) {
            if (!visited.add(current.id())) {
                throw new CmdbException(ErrorCode.CONFLICT,
                        "CI type inheritance cycle detected at " + current.code());
            }
            chain.add(current);
            Long parentId = current.parentId();
            if (parentId == null) {
                break;
            }
            final CiType child = current;
            current = ciTypeMapper.findById(parentId)
                    .orElseThrow(() -> new CmdbException(ErrorCode.NOT_FOUND,
                            "Parent CI type " + child.parentId() + " of " + child.code() + " not found"));
        }
        Collections.reverse(chain);

        Map<String, AttrDef> merged = new LinkedHashMap<>();
        for (CiType ancestor : chain) {
            for (AttrDef attr : attrDefMapper.findByTypeId(ancestor.id())) {
                merged.put(attr.code(), attr);
            }
        }
        List<AttrDef> attrs = new ArrayList<>(merged.values());
        attrs.sort(Comparator.comparingInt(AttrDef::sortNo).thenComparing(AttrDef::code));
        return attrs;
    }

    private List<AttrDef> prepareAttrs(long typeId, String typeCode, List<AttrDefCmd> cmds) {
        Set<String> seen = new LinkedHashSet<>();
        List<AttrDef> prepared = new ArrayList<>();
        for (AttrDefCmd cmd : cmds) {
            AttrDef attr = toAttrDef(typeId, cmd);
            if (!seen.add(attr.code())) {
                throw new CmdbException(ErrorCode.DUPLICATE,
                        "Duplicate attribute code " + attr.code() + " on CI type " + typeCode);
            }
            prepared.add(attr);
        }
        return prepared;
    }

    private AttrDef toAttrDef(long typeId, AttrDefCmd cmd) {
        Objects.requireNonNull(cmd, "attr cmd");
        String code = requireText(cmd.code(), "attribute code");
        if (!CODE_PATTERN.matcher(code).matches()) {
            throw invalid("Attribute code must match " + CODE_PATTERN.pattern() + ": " + code);
        }
        checkMaxLength(code, "attribute code", 64);
        String name = trimToNull(cmd.name()) == null ? code : cmd.name().trim();
        checkMaxLength(name, "attribute name", 128);
        String dataType = trimToNull(cmd.dataType()) == null ? AttrDef.TYPE_STRING : cmd.dataType().trim().toLowerCase();
        if (!DATA_TYPES.contains(dataType)) {
            throw invalid("Unknown data type " + dataType + " for attribute " + code
                    + " (allowed: " + DATA_TYPES + ")");
        }
        if (AttrDef.TYPE_ENUM.equals(dataType) && cmd.enumValues().isEmpty()) {
            throw invalid("Attribute " + code + " of data type enum requires enumValues");
        }
        String authority = trimToNull(cmd.authority()) == null ? "cloud_api" : cmd.authority().trim().toLowerCase();
        if (!AUTHORITIES.contains(authority)) {
            throw invalid("Unknown authority " + authority + " for attribute " + code
                    + " (allowed: " + AUTHORITIES + ")");
        }
        String validator = trimToNull(cmd.validator());
        if (validator != null) {
            checkMaxLength(validator, "validator", 512);
            try {
                Pattern.compile(validator);
            } catch (PatternSyntaxException e) {
                throw invalid("Attribute " + code + " has an invalid validator regex: " + validator);
            }
        }
        return new AttrDef(null, typeId, code, name, dataType, cmd.required(), cmd.enumValues(),
                cmd.defaultValue(), validator, cmd.sensitive(), authority, cmd.searchable(),
                cmd.sortNo(), trimToNull(cmd.description()));
    }

    private Long resolveTypeId(String typeCode, String field) {
        String code = trimToNull(typeCode);
        if (code == null) {
            return null;
        }
        return ciTypeMapper.findByCode(code)
                .map(CiType::id)
                .orElseThrow(() -> new CmdbException(ErrorCode.NOT_FOUND,
                        "CI type referenced by " + field + " not found: " + code));
    }

    private static String typeError(AttrDef def, Object value) {
        switch (def.dataType()) {
            case AttrDef.TYPE_STRING:
                return value instanceof CharSequence || value instanceof Character
                        ? null : "expected a string";
            case AttrDef.TYPE_INT:
                if (value instanceof Byte || value instanceof Short
                        || value instanceof Integer || value instanceof Long) {
                    return null;
                }
                if (value instanceof Number number) {
                    try {
                        BigDecimal decimal = new BigDecimal(number.toString());
                        return decimal.stripTrailingZeros().scale() > 0 ? "expected an integer" : null;
                    } catch (NumberFormatException e) {
                        return "expected an integer";
                    }
                }
                if (value instanceof CharSequence text) {
                    try {
                        Long.parseLong(text.toString().trim());
                        return null;
                    } catch (NumberFormatException e) {
                        return "expected an integer";
                    }
                }
                return "expected an integer";
            case AttrDef.TYPE_DECIMAL:
                if (value instanceof Number number) {
                    try {
                        new BigDecimal(number.toString());
                        return null;
                    } catch (NumberFormatException e) {
                        return "expected a decimal number";
                    }
                }
                if (value instanceof CharSequence text) {
                    try {
                        new BigDecimal(text.toString().trim());
                        return null;
                    } catch (NumberFormatException e) {
                        return "expected a decimal number";
                    }
                }
                return "expected a decimal number";
            case AttrDef.TYPE_BOOL:
                if (value instanceof Boolean) {
                    return null;
                }
                if (value instanceof CharSequence text) {
                    String normalized = text.toString().trim();
                    return "true".equalsIgnoreCase(normalized) || "false".equalsIgnoreCase(normalized)
                            ? null : "expected a boolean";
                }
                return "expected a boolean";
            case AttrDef.TYPE_DATETIME:
                // Only the canonical shapes are accepted: the write path persists
                // datetime attributes in one canonical form (Instant.toString()),
                // so an arbitrary TemporalAccessor (e.g. LocalTime) must not slip
                // through validation (review NB4).
                if (value instanceof Instant || value instanceof OffsetDateTime
                        || value instanceof ZonedDateTime || value instanceof LocalDateTime
                        || value instanceof LocalDate) {
                    return null;
                }
                if (value instanceof CharSequence text) {
                    return isIsoDateTime(text.toString().trim()) ? null : "expected an ISO-8601 datetime";
                }
                return "expected an ISO-8601 datetime";
            case AttrDef.TYPE_ENUM:
                if (!(value instanceof CharSequence) && !(value instanceof Character)) {
                    return "must be one of " + String.join(", ", def.enumValues());
                }
                return def.enumValues().contains(value.toString())
                        ? null : "must be one of " + String.join(", ", def.enumValues());
            case AttrDef.TYPE_JSON:
                if (value instanceof Map<?, ?> || value instanceof Collection<?>) {
                    return null;
                }
                if (value instanceof CharSequence text) {
                    try {
                        JSON.readTree(text.toString());
                        return null;
                    } catch (JsonProcessingException e) {
                        return "expected valid JSON";
                    }
                }
                return "expected a JSON object or array";
            default:
                return null;
        }
    }

    private static String regexError(AttrDef def, Object value) {
        String validator = def.validator();
        if (validator == null || validator.isBlank()) {
            return null;
        }
        Pattern pattern;
        try {
            pattern = Pattern.compile(validator);
        } catch (PatternSyntaxException e) {
            throw new CmdbException(ErrorCode.INTERNAL_ERROR,
                    "Attribute " + def.code() + " has an invalid validator regex: " + validator, null, e);
        }
        String text = value instanceof CharSequence ? value.toString() : String.valueOf(value);
        return pattern.matcher(text).matches() ? null : "does not match " + validator;
    }

    private static boolean isIsoDateTime(String text) {
        for (int attempt = 0; attempt < 5; attempt++) {
            try {
                switch (attempt) {
                    case 0 -> Instant.parse(text);
                    case 1 -> OffsetDateTime.parse(text);
                    case 2 -> ZonedDateTime.parse(text);
                    case 3 -> LocalDateTime.parse(text);
                    default -> LocalDate.parse(text);
                }
                return true;
            } catch (DateTimeException ignored) {
                // try the next accepted ISO-8601 shape
            }
        }
        return false;
    }

    private static boolean isBlank(Object value) {
        // Only null and blank text mean "not supplied"; an empty JSON object or
        // array is a perfectly valid value for a required json attribute.
        return value == null || (value instanceof CharSequence text && text.toString().isBlank());
    }

    private static String requireText(String value, String field) {
        String text = trimToNull(value);
        if (text == null) {
            throw invalid(field + " is required");
        }
        return text;
    }

    /** Mirrors the VARCHAR limits of the V2 schema so bad input never reaches the database. */
    private static void checkMaxLength(String value, String field, int maxLength) {
        if (value != null && value.length() > maxLength) {
            throw invalid(field + " must be at most " + maxLength + " characters (was "
                    + value.length() + ")");
        }
    }

    /**
     * A child type may override most properties of an inherited attribute, but
     * required-ness is monotonic: a required parent attribute can never become
     * optional in a subtype.
     */
    private void assertRequiredNotRelaxed(CiType parent, List<AttrDef> declared) {
        Map<String, AttrDef> inherited = new LinkedHashMap<>();
        for (AttrDef attr : effectiveAttrs(parent)) {
            inherited.put(attr.code(), attr);
        }
        for (AttrDef attr : declared) {
            AttrDef parentAttr = inherited.get(attr.code());
            if (parentAttr != null && parentAttr.required() && !attr.required()) {
                throw invalid("Attribute " + attr.code() + " is required by parent CI type "
                        + parent.code() + " and cannot be relaxed to optional");
            }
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

    private static CmdbException duplicateType(String code) {
        return new CmdbException(ErrorCode.DUPLICATE, "CI type already exists: " + code,
                Map.of("code", code));
    }

    private static CmdbException duplicateRelType(String code) {
        return new CmdbException(ErrorCode.DUPLICATE, "Relation type already exists: " + code,
                Map.of("code", code));
    }
}