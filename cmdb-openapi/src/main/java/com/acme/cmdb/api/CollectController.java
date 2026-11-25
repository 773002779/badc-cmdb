package com.acme.cmdb.api;

import com.acme.cmdb.api.dto.CollectTaskRequest;
import com.acme.cmdb.discovery.app.CollectAdminService;
import com.acme.cmdb.discovery.app.CollectRunSummary;
import com.acme.cmdb.discovery.app.CollectStats;
import com.acme.cmdb.discovery.app.CollectTaskSummary;
import com.acme.cmdb.discovery.app.ReconcileReport;
import com.acme.cmdb.discovery.app.ReconcileService;
import com.acme.cmdb.security.RequiresPermission;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/** Collection task administration and run history (FR-DIS). */
@RestController
@RequestMapping("/api/v1/discovery")
@RequiresPermission("discovery:read")
public class CollectController {

    private final CollectAdminService adminService;
    private final ReconcileService reconcileService;

    public CollectController(CollectAdminService adminService,
                             ReconcileService reconcileService) {
        this.adminService = adminService;
        this.reconcileService = reconcileService;
    }

    @GetMapping("/collect-tasks")
    public List<CollectTaskSummary> tasks() {
        return adminService.listTasks();
    }

    @PostMapping("/collect-tasks")
    @RequiresPermission("discovery:write")
    @ResponseStatus(HttpStatus.CREATED)
    public CollectTaskSummary create(@RequestBody CollectTaskRequest request) {
        long id = adminService.create(request.toCommand(0));
        return adminService.listTasks().stream().filter(task -> task.id() == id)
                .findFirst().orElseThrow();
    }

    @PutMapping("/collect-tasks/{id}")
    @RequiresPermission("discovery:write")
    public CollectTaskSummary update(@PathVariable long id,
                                     @RequestBody CollectTaskRequest request) {
        adminService.update(id, request.toCommand(0));
        return adminService.listTasks().stream().filter(task -> task.id() == id)
                .findFirst().orElseThrow();
    }

    @PostMapping("/collect-tasks/{id}/enabled")
    @RequiresPermission("discovery:write")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void toggle(@PathVariable long id, @RequestParam("value") boolean value) {
        adminService.setEnabled(id, value);
    }

    @DeleteMapping("/collect-tasks/{id}")
    @RequiresPermission("discovery:write")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void delete(@PathVariable long id) {
        adminService.delete(id);
    }

    /** Manual run; identical to the scheduled path (retries, cursor, missing detection). */
    @PostMapping("/collect-tasks/{id}/run")
    @RequiresPermission("discovery:write")
    public CollectStats run(@PathVariable long id,
                            @RequestParam(name = "trigger", defaultValue = "manual")
                            String trigger) {
        return adminService.run(id, trigger);
    }

    @GetMapping("/collect-tasks/{id}/runs")
    public List<CollectRunSummary> runs(@PathVariable long id,
                                        @RequestParam(name = "limit", defaultValue = "20")
                                        int limit) {
        return adminService.runs(id, limit);
    }

    @GetMapping("/runs/recent")
    public List<CollectRunSummary> recentRuns(
            @RequestParam(name = "limit", defaultValue = "10") int limit) {
        return adminService.recentRuns(limit);
    }

    /**
     * Cloud-vs-CMDB reconciliation for one account/region (FR-DIS-13). The
     * same service backs the daily scheduled run.
     */
    @PostMapping("/reconcile")
    @RequiresPermission("discovery:write")
    public ReconcileReport reconcile(
            @RequestParam(name = "account_id") long accountId,
            @RequestParam(name = "region", required = false) String region) {
        return reconcileService.reconcile(accountId, region);
    }
}