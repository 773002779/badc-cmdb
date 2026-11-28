package com.acme.cmdb.api;

import com.acme.cmdb.api.dto.CandidateView;
import com.acme.cmdb.api.dto.ConflictPageView;
import com.acme.cmdb.api.dto.ConflictResolveRequest;
import com.acme.cmdb.api.dto.ConflictView;
import com.acme.cmdb.common.error.CmdbException;
import com.acme.cmdb.common.error.ErrorCode;
import com.acme.cmdb.core.app.CiDetail;
import com.acme.cmdb.core.app.CiQueryService;
import com.acme.cmdb.core.app.ConflictFilter;
import com.acme.cmdb.core.app.ConflictPage;
import com.acme.cmdb.core.app.ConflictResolveCommand;
import com.acme.cmdb.core.app.ConflictResolutionService;
import com.acme.cmdb.core.domain.Candidate;
import com.acme.cmdb.core.domain.ReconcileConflict;
import com.acme.cmdb.security.RequiresPermission;
import com.acme.cmdb.security.UserContext;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.UUID;

/** Field-level conflict console and manual arbitration (M2-3). */
@RestController
@RequestMapping("/api/v1/reconcile/conflicts")
@RequiresPermission("quality:read")
public class ConflictController {

    private final ConflictResolutionService conflictService;
    private final CiQueryService ciQueryService;

    public ConflictController(ConflictResolutionService conflictService,
                             CiQueryService ciQueryService) {
        this.conflictService = conflictService;
        this.ciQueryService = ciQueryService;
    }

    @GetMapping
    public ConflictPageView list(
            @RequestParam(name = "status", defaultValue = "open") String status,
            @RequestParam(name = "ci_id", required = false) String ciId,
            @RequestParam(name = "limit", defaultValue = "20") int limit,
            @RequestParam(name = "offset", defaultValue = "0") int offset) {
        ConflictPage page = conflictService.list(new ConflictFilter(status,
                ciId == null || ciId.isBlank() ? null : parseUuid(ciId, "ci_id"), limit, offset));
        List<ConflictView> items = page.items().stream().map(this::view).toList();
        return new ConflictPageView(items, page.total(), page.limit(), page.offset(),
                conflictService.countsByStatus());
    }

    @PostMapping("/{id}/resolve")
    @RequiresPermission("quality:write")
    public ConflictView resolve(@PathVariable String id,
                                @RequestBody ConflictResolveRequest request) {
        ReconcileConflict resolved = conflictService.resolve(parseUuid(id, "id"),
                new ConflictResolveCommand(request.decision(), request.candidateIndex(),
                        request.comment()), UserContext.actor(), UserContext.requestId());
        return view(resolved);
    }

    private ConflictView view(ReconcileConflict conflict) {
        String ciName = null;
        String ciType = null;
        try {
            CiDetail ci = ciQueryService.get(conflict.ciId());
            ciName = ci.name();
            ciType = ci.typeCode();
        } catch (RuntimeException e) {
            // The CI may have been deleted after the conflict was recorded.
        }
        return new ConflictView(conflict.id(), conflict.ciId(), ciName, ciType,
                conflict.attrCode(), candidates(conflict.candidates()), conflict.status(),
                conflict.resolution(), conflict.resolvedBy(), conflict.resolvedAt(),
                conflict.createdAt());
    }

    private static List<CandidateView> candidates(List<Candidate> candidates) {
        return candidates.stream().map(candidate -> new CandidateView(candidate.source(),
                candidate.value(), candidate.confidence(), candidate.at())).toList();
    }

    private static UUID parseUuid(String raw, String field) {
        try {
            return UUID.fromString(raw);
        } catch (IllegalArgumentException e) {
            throw new CmdbException(ErrorCode.INVALID_REQUEST, field + " must be a UUID");
        }
    }
}