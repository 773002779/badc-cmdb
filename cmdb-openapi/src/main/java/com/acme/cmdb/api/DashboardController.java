package com.acme.cmdb.api;

import com.acme.cmdb.core.app.DashboardService;
import com.acme.cmdb.discovery.app.CollectAdminService;
import com.acme.cmdb.security.RequiresPermission;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.LinkedHashMap;
import java.util.Map;

/** Overview cards and recent activity for the SPA home page. */
@RestController
@RequestMapping("/api/v1/dashboard")
@RequiresPermission("dashboard:read")
public class DashboardController {

    private final DashboardService dashboardService;
    private final CollectAdminService collectAdminService;

    public DashboardController(DashboardService dashboardService,
                               CollectAdminService collectAdminService) {
        this.dashboardService = dashboardService;
        this.collectAdminService = collectAdminService;
    }

    @GetMapping("/overview")
    public Map<String, Object> overview() {
        Map<String, Object> body = new LinkedHashMap<>(dashboardService.overview());
        body.put("collect_runs", collectAdminService.recentRuns(6));
        return body;
    }
}