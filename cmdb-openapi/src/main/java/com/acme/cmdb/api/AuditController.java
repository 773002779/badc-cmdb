package com.acme.cmdb.api;

import com.acme.cmdb.api.dto.AuditView;
import com.acme.cmdb.security.AuditWriter;
import com.acme.cmdb.security.RequiresPermission;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import com.fasterxml.jackson.databind.annotation.JsonNaming;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.Instant;
import java.util.List;

/**
 * Audit trail and hash-chain verification (API design 4.6).
 */
@RestController
@RequestMapping("/api/v1/audit")
@RequiresPermission("audit:read")
public class AuditController {

    private final AuditWriter auditWriter;
    private final ObjectMapper objectMapper;

    public AuditController(AuditWriter auditWriter, ObjectMapper objectMapper) {
        this.auditWriter = auditWriter;
        this.objectMapper = objectMapper;
    }

    @GetMapping("/logs")
    public AuditPage logs(@RequestParam(name = "limit", defaultValue = "50") int limit,
                          @RequestParam(name = "before_id", required = false) Long beforeId) {
        List<AuditView> items = auditWriter.list(limit, beforeId).stream()
                .map(row -> AuditView.of(row, objectMapper))
                .toList();
        Long next = items.size() < limit ? null : items.get(items.size() - 1).id();
        return new AuditPage(items, auditWriter.count(), next, next != null);
    }

    @GetMapping("/verify")
    public AuditWriter.ChainVerification verify(
            @RequestParam(name = "limit", defaultValue = "200") int limit) {
        return auditWriter.verify(limit);
    }

    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    public record AuditPage(List<AuditView> items, long total, Long nextBeforeId, boolean hasMore) {
    }
}