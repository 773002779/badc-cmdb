package com.acme.cmdb.api;

import com.acme.cmdb.api.dto.CiDetailView;
import com.acme.cmdb.api.dto.CiPageView;
import com.acme.cmdb.api.dto.CiView;
import com.acme.cmdb.common.error.CmdbException;
import com.acme.cmdb.common.error.ErrorCode;
import com.acme.cmdb.core.app.CiDetail;
import com.acme.cmdb.core.app.CiPage;
import com.acme.cmdb.core.app.CiQuery;
import com.acme.cmdb.core.app.CiQueryService;
import com.acme.cmdb.core.app.CiSummary;
import com.acme.cmdb.core.app.CursorPage;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Read API of the CI aggregate (API design 1.1).
 *
 * <p>Authentication/authorization are intentionally absent for M1; Task 10 adds
 * them. Sensitive attributes are already masked here, deny-by-default, so the
 * endpoint is safe before RBAC lands.</p>
 */
@RestController
@RequestMapping("/api/v1/cis")
public class CiController {

    private final CiQueryService ciQueryService;
    private final FieldMasker fieldMasker;

    public CiController(CiQueryService ciQueryService, FieldMasker fieldMasker) {
        this.ciQueryService = ciQueryService;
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