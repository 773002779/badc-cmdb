package com.acme.cmdb.api;

import com.acme.cmdb.api.dto.TaskActionRequest;
import com.acme.cmdb.api.dto.TaskCreateRequest;
import com.acme.cmdb.common.error.CmdbException;
import com.acme.cmdb.common.error.ErrorCode;
import com.acme.cmdb.quality.app.GovernanceMetrics;
import com.acme.cmdb.quality.app.GovernanceService;
import com.acme.cmdb.quality.app.TaskAction;
import com.acme.cmdb.quality.app.TaskCommand;
import com.acme.cmdb.quality.app.TaskDetail;
import com.acme.cmdb.quality.app.TaskFilter;
import com.acme.cmdb.quality.app.TaskPage;
import com.acme.cmdb.quality.domain.GovernanceTask;
import com.acme.cmdb.security.RequiresPermission;
import com.acme.cmdb.security.UserContext;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import java.util.UUID;

/** Governance tasks and SLA metrics (M2-3, design API 2.3). */
@RestController
@RequestMapping("/api/v1/governance")
@RequiresPermission("quality:read")
public class GovernanceController {

    private final GovernanceService governanceService;

    public GovernanceController(GovernanceService governanceService) {
        this.governanceService = governanceService;
    }

    @GetMapping("/tasks")
    public TaskPage tasks(
            @RequestParam(name = "status", required = false) String status,
            @RequestParam(name = "assignee", required = false) String assignee,
            @RequestParam(name = "priority", required = false) String priority,
            @RequestParam(name = "overdue", required = false) Boolean overdue,
            @RequestParam(name = "ci_id", required = false) String ciId,
            @RequestParam(name = "limit", defaultValue = "50") int limit,
            @RequestParam(name = "offset", defaultValue = "0") int offset) {
        return governanceService.tasks(new TaskFilter(status, assignee, priority, overdue,
                ciId == null || ciId.isBlank() ? null : parseUuid(ciId, "ci_id"), limit, offset));
    }

    @GetMapping("/tasks/{id}")
    public TaskDetail task(@PathVariable String id) {
        return governanceService.detail(parseUuid(id, "id"));
    }

    @PostMapping("/tasks")
    @RequiresPermission("quality:write")
    @ResponseStatus(HttpStatus.CREATED)
    public GovernanceTask create(@RequestBody TaskCreateRequest request) {
        return governanceService.create(new TaskCommand(request.issueId(), request.ciId(),
                request.title(), request.description(), request.assignee(), request.priority(),
                request.dueAt()), UserContext.actor());
    }

    @PostMapping("/tasks/{id}/assign")
    @RequiresPermission("quality:write")
    public GovernanceTask assign(@PathVariable String id,
                                 @RequestBody(required = false) TaskActionRequest request) {
        return governanceService.assign(parseUuid(id, "id"), action(request), UserContext.actor());
    }

    @PostMapping("/tasks/{id}/fix")
    @RequiresPermission("quality:write")
    public GovernanceTask fix(@PathVariable String id,
                              @RequestBody(required = false) TaskActionRequest request) {
        return governanceService.fix(parseUuid(id, "id"), action(request), UserContext.actor());
    }

    @PostMapping("/tasks/{id}/verify")
    @RequiresPermission("quality:write")
    public GovernanceTask verify(@PathVariable String id,
                                 @RequestBody TaskActionRequest request) {
        return governanceService.verify(parseUuid(id, "id"), action(request),
                UserContext.actor());
    }

    /** Design endpoint: close needs a preceding fix (and ideally a review). */
    @PostMapping("/tasks/{id}/close")
    @RequiresPermission("quality:write")
    public GovernanceTask close(@PathVariable String id,
                                @RequestBody(required = false) TaskActionRequest request) {
        return governanceService.close(parseUuid(id, "id"), action(request), UserContext.actor());
    }

    @PostMapping("/tasks/{id}/ignore")
    @RequiresPermission("quality:write")
    public GovernanceTask ignore(@PathVariable String id,
                                 @RequestBody TaskActionRequest request) {
        return governanceService.ignore(parseUuid(id, "id"), action(request),
                UserContext.actor());
    }

    @PostMapping("/tasks/{id}/reopen")
    @RequiresPermission("quality:write")
    public GovernanceTask reopen(@PathVariable String id,
                                 @RequestBody(required = false) TaskActionRequest request) {
        return governanceService.reopen(parseUuid(id, "id"), action(request),
                UserContext.actor());
    }

    @GetMapping("/metrics")
    public GovernanceMetrics metrics() {
        return governanceService.metrics();
    }

    private static TaskAction action(TaskActionRequest request) {
        return request == null ? new TaskAction(null, null, null)
                : new TaskAction(request.assignee(), request.comment(), request.passed());
    }

    private static UUID parseUuid(String raw, String field) {
        try {
            return UUID.fromString(raw);
        } catch (IllegalArgumentException e) {
            throw new CmdbException(ErrorCode.INVALID_REQUEST, field + " must be a UUID");
        }
    }
}