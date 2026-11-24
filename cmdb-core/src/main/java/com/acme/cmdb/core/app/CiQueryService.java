package com.acme.cmdb.core.app;

import com.acme.cmdb.common.error.CmdbException;
import com.acme.cmdb.common.error.ErrorCode;
import com.acme.cmdb.core.domain.Ci;
import com.acme.cmdb.core.infra.CiHistoryMapper;
import com.acme.cmdb.core.infra.CiMapper;
import com.acme.cmdb.core.infra.CiTagMapper;
import com.acme.cmdb.model.app.ModelService;
import com.acme.cmdb.model.domain.CiType;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

/**
 * Read side of the CI aggregate (API design 1.1).
 *
 * <p>Pagination is keyset-based on {@code (updated_at, id)} descending, which
 * makes page boundaries stable under concurrent inserts and avoids the
 * {@code OFFSET} deep-pagination problem. The cursor is opaque to clients:
 * base64url of {@code "<updatedAt>|<uuid>"}. A malformed cursor is
 * {@code CMDB-4001}, an unknown CI is {@code CMDB-4040}, an unknown CI type is
 * also {@code CMDB-4040} (it is a path/reference error, not a payload error).</p>
 *
 * <p>This service never returns soft-deleted CIs and performs no authorization
 * or field masking; both belong to the web/security layers.</p>
 */
@Service
public class CiQueryService implements CiProjectionSource {

    public static final int DEFAULT_PAGE_SIZE = 20;
    public static final int MAX_PAGE_SIZE = 200;

    private static final String CURSOR_SEPARATOR = "|";

    private final CiMapper ciMapper;
    private final CiTagMapper tagMapper;
    private final CiHistoryMapper historyMapper;
    private final ModelService modelService;

    public CiQueryService(CiMapper ciMapper, CiTagMapper tagMapper, CiHistoryMapper historyMapper,
                          ModelService modelService) {
        this.ciMapper = ciMapper;
        this.tagMapper = tagMapper;
        this.historyMapper = historyMapper;
        this.modelService = modelService;
    }

    /** Change history of one CI, oldest first; the CI itself must exist. */
    @Transactional(readOnly = true)
    public List<com.acme.cmdb.core.domain.CiHistory> history(UUID ciId) {
        Objects.requireNonNull(ciId, "ciId");
        get(ciId);
        return historyMapper.findByCi(ciId);
    }

    /** One filtered page ordered by latest change first. */
    @Transactional(readOnly = true)
    public CiPage list(CiQuery query, CursorPage page) {
        Objects.requireNonNull(query, "query");
        int pageSize = pageSize(page);
        Cursor cursor = decode(page == null ? null : page.cursor());
        List<Long> typeIds = resolveTypeIds(query.types());
        List<String> statuses = normalizeStatuses(query.statuses());

        List<Ci> rows = ciMapper.findPage(typeIds, statuses, blankToNull(query.env()),
                positiveOrNull(query.ownerId(), "owner_id"),
                positiveOrNull(query.orgUnitId(), "org_unit_id"), query.tags(),
                blankToNull(query.ip()), blankToNull(query.nameLike()), query.updatedSince(),
                cursor == null ? null : cursor.updatedAt(),
                cursor == null ? null : cursor.id(), pageSize + 1);
        return toPage(rows, pageSize);
    }

    /** Keyword search over name, unique key, tag values and attribute values. */
    @Transactional(readOnly = true)
    public CiPage search(String keyword, CursorPage page) {
        String term = blankToNull(keyword);
        if (term == null) {
            throw new CmdbException(ErrorCode.INVALID_REQUEST, "q is required");
        }
        int pageSize = pageSize(page);
        Cursor cursor = decode(page == null ? null : page.cursor());
        List<Ci> rows = ciMapper.search(term,
                cursor == null ? null : cursor.updatedAt(),
                cursor == null ? null : cursor.id(), pageSize + 1);
        return toPage(rows, pageSize);
    }

    /**
     * Streams every live CI in pages (graph rebuild). Uses the same keyset
     * pagination as the API so a rebuild never holds a transaction open across
     * the whole table.
     */
    @Override
    public void forEachCi(java.util.function.Consumer<CiSummary> consumer) {
        Objects.requireNonNull(consumer, "consumer");
        String cursor = null;
        do {
            CiPage page = list(CiQuery.empty(), new CursorPage(cursor, MAX_PAGE_SIZE));
            page.items().forEach(consumer);
            cursor = page.nextCursor();
        } while (cursor != null);
    }

    /** @throws CmdbException {@code CMDB-4040} when the CI does not exist or is deleted */
    @Transactional(readOnly = true)
    public CiDetail get(UUID id) {
        Objects.requireNonNull(id, "id");
        Ci ci = ciMapper.findById(id)
                .orElseThrow(() -> new CmdbException(ErrorCode.NOT_FOUND, "CI not found: " + id));
        return CiDetail.of(ci, typeCodes().getOrDefault(ci.typeId(), "unknown"),
                tagMapper.findByCi(ci.id()));
    }

    // ------------------------------------------------------------------
    // Pagination
    // ------------------------------------------------------------------

    private CiPage toPage(List<Ci> rows, int pageSize) {
        if (rows.isEmpty()) {
            return CiPage.empty();
        }
        boolean hasMore = rows.size() > pageSize;
        List<Ci> visible = hasMore ? rows.subList(0, pageSize) : rows;
        Map<Long, String> typeCodes = typeCodes();
        List<UUID> ids = visible.stream().map(Ci::id).toList();
        Map<UUID, Map<String, String>> tags = tagMapper.findByCiIds(ids);

        List<CiSummary> items = new ArrayList<>(visible.size());
        for (Ci ci : visible) {
            items.add(CiSummary.of(ci, typeCodes.getOrDefault(ci.typeId(), "unknown"),
                    tags.getOrDefault(ci.id(), Map.of())));
        }
        Ci last = visible.get(visible.size() - 1);
        String nextCursor = hasMore ? encode(last.updatedAt(), last.id()) : null;
        return new CiPage(items, nextCursor, hasMore);
    }

    private static int pageSize(CursorPage page) {
        if (page == null) {
            return DEFAULT_PAGE_SIZE;
        }
        int size = page.pageSize();
        if (size < 1 || size > MAX_PAGE_SIZE) {
            throw new CmdbException(ErrorCode.INVALID_REQUEST,
                    "page_size must be within [1, " + MAX_PAGE_SIZE + "]: " + size);
        }
        return size;
    }

    private static String encode(Instant updatedAt, UUID id) {
        String raw = updatedAt + CURSOR_SEPARATOR + id;
        return Base64.getUrlEncoder().withoutPadding()
                .encodeToString(raw.getBytes(StandardCharsets.UTF_8));
    }

    private static Cursor decode(String cursor) {
        String value = blankToNull(cursor);
        if (value == null) {
            return null;
        }
        try {
            String raw = new String(Base64.getUrlDecoder().decode(value), StandardCharsets.UTF_8);
            int separator = raw.lastIndexOf(CURSOR_SEPARATOR);
            if (separator <= 0) {
                throw new IllegalArgumentException("missing separator");
            }
            return new Cursor(Instant.parse(raw.substring(0, separator)),
                    UUID.fromString(raw.substring(separator + 1)));
        } catch (RuntimeException e) {
            throw new CmdbException(ErrorCode.INVALID_REQUEST, "Invalid cursor: " + cursor);
        }
    }

    private record Cursor(Instant updatedAt, UUID id) {
    }

    // ------------------------------------------------------------------
    // Filters
    // ------------------------------------------------------------------

    private List<Long> resolveTypeIds(List<String> types) {
        if (types == null || types.isEmpty()) {
            return List.of();
        }
        List<Long> ids = new ArrayList<>(types.size());
        for (String type : types) {
            ids.add(modelService.getType(type).id());
        }
        return List.copyOf(ids);
    }

    private static List<String> normalizeStatuses(List<String> statuses) {
        if (statuses == null || statuses.isEmpty()) {
            return List.of();
        }
        List<String> normalized = new ArrayList<>(statuses.size());
        for (String status : statuses) {
            String value = status == null ? "" : status.trim().toLowerCase(Locale.ROOT);
            if (!Ci.STATUSES.contains(value)) {
                throw new CmdbException(ErrorCode.INVALID_REQUEST,
                        "Unknown CI status '" + status + "': allowed " + Ci.STATUSES);
            }
            normalized.add(value);
        }
        return List.copyOf(normalized);
    }

    private static Long positiveOrNull(Long value, String field) {
        if (value == null) {
            return null;
        }
        if (value < 1) {
            throw new CmdbException(ErrorCode.INVALID_REQUEST, field + " must be positive: " + value);
        }
        return value;
    }

    private Map<Long, String> typeCodes() {
        Map<Long, String> codes = new LinkedHashMap<>();
        for (CiType type : modelService.listTypes()) {
            codes.put(type.id(), type.code());
        }
        return codes;
    }

    private static String blankToNull(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }
}