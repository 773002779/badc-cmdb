package com.acme.cmdb.api;

import com.acme.cmdb.api.dto.CiDetailView;
import com.acme.cmdb.api.dto.CiHistoryView;
import com.acme.cmdb.api.dto.CiPageView;
import com.acme.cmdb.api.dto.CiView;
import com.acme.cmdb.api.dto.CiWriteRequest;
import com.acme.cmdb.common.error.CmdbException;
import com.acme.cmdb.common.error.ErrorCode;
import com.acme.cmdb.core.app.CiDetail;
import com.acme.cmdb.core.app.CiPage;
import com.acme.cmdb.core.app.CiQuery;
import com.acme.cmdb.core.app.CiQueryService;
import com.acme.cmdb.core.app.CiSummary;
import com.acme.cmdb.core.app.CiWriteCommand;
import com.acme.cmdb.core.app.CiWriteResult;
import com.acme.cmdb.core.app.CiWriteService;
import com.acme.cmdb.core.app.CursorPage;
import com.acme.cmdb.core.domain.CiHistory;
import com.acme.cmdb.security.RequiresPermission;
import com.acme.cmdb.security.UserContext;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * CI read and manual-write API (API design 1.1/1.3).
 *
 * <p>Sensitive attributes are masked deny-by-default; Task 10's
 * {@code RbacSensitiveAttributePolicy} lets a holder of
 * {@code ci:sensitive:read} see real values. Manual writes always go through
 * {@link CiWriteService}, so validation, optimistic locking, history, outbox and
 * audit are identical to the collector path.</p>
 */
@RestController
@RequestMapping("/api/v1/cis")
@RequiresPermission("ci:read")
public class CiController {

    private static final String SOURCE = "manual";

    private final CiQueryService ciQueryService;
    private final CiWriteService ciWriteService;
    private final FieldMasker fieldMasker;

    public CiController(CiQueryService ciQueryService, CiWriteService ciWriteService,
                        FieldMasker fieldMasker) {
        this.ciQueryService = ciQueryService;
        this.ciWriteService = ciWriteService;
        this.fieldMasker = fieldMasker;
    }

    @GetMapping
    public CiPageView<CiView> list(
            @RequestParam(name = "type", required = false) List<String> types,
            @RequestParam(name = "status", required = false) List<String> statuses,
            @RequestParam(name = "env", required = false) String env,
            @RequestParam(name = "owner_id", required = false) Long ownerId,
            @RequestParam(name = "org_unit_id", required = false) Long orgUnitId,
            @RequestParam(name = "tag", required = false) List<String> tags,
            @RequestParam(name = "ip", required = false) String ip,
            @RequestParam(name = "name_like", required = false) String nameLike,
            @RequestParam(name = "updated_since", required = false)
            @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) Instant updatedSince,
            @RequestParam(name = "cursor", required = false) String cursor,
            @RequestParam(name = "page_size", defaultValue = "20") int pageSize) {
        CiQuery query = new CiQuery(types, statuses, env, ownerId, orgUnitId, parseTags(tags),
                ip, nameLike, updatedSince);
        return view(ciQueryService.list(query, new CursorPage(cursor, pageSize)));
    }

    @GetMapping("/search")
    public CiPageView<CiView> search(
            @RequestParam(name = "q") String keyword,
            @RequestParam(name = "cursor", required = false) String cursor,
            @RequestParam(name = "page_size", defaultValue = "20") int pageSize) {
        return view(ciQueryService.search(keyword, new CursorPage(cursor, pageSize)));
    }

    @GetMapping("/{id}")
    public CiDetailView get(@PathVariable String id) {
        return fieldMasker.mask(detail(ciQueryService.get(parseId(id))));
    }

    /** Upsert by unique key; without {@code unique_key} a manual key is generated. */
    @PostMapping
    @RequiresPermission("ci:write")
    public ResponseEntity<CiDetailView> create(@RequestBody CiWriteRequest request,
                                               @RequestHeader(name = "If-Match", required = false)
                                               String ifMatch) {
        if (request.type() == null || request.type().isBlank()) {
            throw new CmdbException(ErrorCode.INVALID_REQUEST, "type is required");
        }
        String uniqueKey = request.uniqueKey() == null || request.uniqueKey().isBlank()
                ? "manual:" + UUID.randomUUID() : request.uniqueKey().trim();
        CiWriteResult result = ciWriteService.write(new CiWriteCommand(
                SOURCE, request.type(), uniqueKey,
                request.name() == null || request.name().isBlank() ? uniqueKey : request.name(),
                request.attrs(), request.tags(), UserContext.actor(), request.lockAttrs(),
                parseVersion(request.expectedVersion(), ifMatch), request.status(), request.env(),
                request.ownerId(), request.orgUnitId(), UserContext.requestId()));
        CiDetailView body = fieldMasker.mask(detail(ciQueryService.get(result.ciId())));
        return ResponseEntity.status(result.created() ? HttpStatus.CREATED : HttpStatus.OK)
                .body(body);
    }

    /** Merge patch of an existing CI; {@code If-Match} or {@code expected_version} guards races. */
    @PutMapping("/{id}")
    @RequiresPermission("ci:write")
    public CiDetailView update(@PathVariable String id, @RequestBody CiWriteRequest request,
                               @RequestHeader(name = "If-Match", required = false) String ifMatch) {
        CiDetail existing = ciQueryService.get(parseId(id));
        if (request.type() != null && !request.type().isBlank()
                && !request.type().equals(existing.typeCode())) {
            throw new CmdbException(ErrorCode.INVALID_REQUEST,
                    "type cannot be changed: " + existing.typeCode());
        }
        CiWriteResult result = ciWriteService.write(new CiWriteCommand(
                SOURCE, existing.typeCode(), existing.uniqueKey(), request.name(),
                request.attrs(), request.tags(), UserContext.actor(), request.lockAttrs(),
                parseVersion(request.expectedVersion(), ifMatch), request.status(), request.env(),
                request.ownerId(), request.orgUnitId(), UserContext.requestId()));
        return fieldMasker.mask(detail(ciQueryService.get(result.ciId())));
    }

    @GetMapping("/{id}/history")
    public List<CiHistoryView> history(@PathVariable String id) {
        UUID ciId = parseId(id);
        CiDetail detail = ciQueryService.get(ciId);
        return ciQueryService.history(ciId).stream()
                .map(row -> CiHistoryView.of(row,
                        filter(detail.typeCode(), row.before()),
                        filter(detail.typeCode(), row.after())))
                .toList();
    }

    private Map<String, Object> filter(String typeCode, Map<String, Object> snapshot) {
        if (snapshot == null) {
            return null;
        }
        Object attrs = snapshot.get("attrs");
        if (!(attrs instanceof Map<?, ?> attrMap)) {
            return snapshot;
        }
        @SuppressWarnings("unchecked")
        Map<String, Object> typed = (Map<String, Object>) attrMap;
        Map<String, Object> copy = new LinkedHashMap<>(snapshot);
        copy.put("attrs", fieldMasker.filter(typeCode, typed));
        return copy;
    }

    private CiPageView<CiView> view(CiPage page) {
        List<CiView> items = page.items().stream()
                .map(this::view)
                .map(item -> fieldMasker.mask(item))
                .toList();
        return new CiPageView<>(items, page.nextCursor(), page.hasMore());
    }

    private CiView view(CiSummary ci) {
        return new CiView(ci.id(), ci.typeCode(), ci.name(), ci.status(), ci.env(),
                ci.ownerId(), ci.orgUnitId(), ci.attrs(), ci.tags(), List.of(),
                ci.qualityScore(), ci.confidence(), ci.source(), ci.version(), ci.updatedAt());
    }

    private static CiDetailView detail(CiDetail ci) {
        return new CiDetailView(ci.id(), ci.typeCode(), ci.name(), ci.uniqueKey(), ci.status(),
                ci.env(), ci.ownerId(), ci.orgUnitId(), ci.attrs(), ci.tags(), List.of(),
                ci.qualityScore(), ci.confidence(), ci.source(), ci.version(), ci.createdAt(),
                ci.updatedAt());
    }

    private static UUID parseId(String id) {
        try {
            return UUID.fromString(id);
        } catch (IllegalArgumentException e) {
            throw new CmdbException(ErrorCode.INVALID_REQUEST, "Invalid CI id: " + id);
        }
    }

    private static Long parseVersion(Long bodyVersion, String ifMatch) {
        if (bodyVersion != null) {
            return bodyVersion;
        }
        if (ifMatch == null || ifMatch.isBlank() || "*".equals(ifMatch.trim())) {
            return null;
        }
        String value = ifMatch.trim();
        if (value.startsWith("W/")) {
            value = value.substring(2);
        }
        value = value.replace("\"", "");
        try {
            return Long.parseLong(value);
        } catch (NumberFormatException e) {
            throw new CmdbException(ErrorCode.INVALID_REQUEST, "Invalid If-Match: " + ifMatch);
        }
    }

    /** {@code tag=key:value} repeats with AND semantics. */
    private static Map<String, String> parseTags(List<String> rawTags) {
        if (rawTags == null || rawTags.isEmpty()) {
            return Map.of();
        }
        Map<String, String> tags = new LinkedHashMap<>();
        for (String raw : rawTags) {
            String tag = raw == null ? "" : raw.trim();
            int separator = tag.indexOf(':');
            if (separator <= 0 || separator == tag.length() - 1) {
                throw new CmdbException(ErrorCode.INVALID_REQUEST,
                        "tag must be in 'key:value' form: " + raw);
            }
            String key = tag.substring(0, separator).trim();
            String value = tag.substring(separator + 1).trim();
            if (key.isEmpty() || value.isEmpty()) {
                throw new CmdbException(ErrorCode.INVALID_REQUEST,
                        "tag must be in 'key:value' form: " + raw);
            }
            tags.put(key, value);
        }
        return tags;
    }
}