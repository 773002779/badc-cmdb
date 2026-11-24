package com.acme.cmdb.api;

import com.acme.cmdb.core.app.InventoryQuery;
import com.acme.cmdb.core.app.InventoryService;
import com.acme.cmdb.security.RequiresPermission;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

/**
 * Ansible dynamic inventory (FR-API, API design 1.8).
 *
 * <pre>
 * GET /api/v1/inventory/ansible?group_by=service&amp;include=hostvars
 * </pre>
 */
@RestController
@RequestMapping("/api/v1/inventory")
public class InventoryController {

    private final InventoryService inventoryService;

    public InventoryController(InventoryService inventoryService) {
        this.inventoryService = inventoryService;
    }

    @GetMapping("/ansible")
    @RequiresPermission("inventory:read")
    public Map<String, Object> ansible(
            @RequestParam(name = "group_by", defaultValue = "service") String groupBy,
            @RequestParam(name = "tag_key", required = false) String tagKey,
            @RequestParam(name = "tag", required = false) String tag,
            @RequestParam(name = "env", required = false) String env,
            @RequestParam(name = "include", required = false) String include,
            @RequestParam(name = "limit", defaultValue = "5000") int limit) {
        boolean hostvars = include != null && include.contains("hostvars");
        return inventoryService.ansible(new InventoryQuery(groupBy, tagKey, tag, env, hostvars,
                limit));
    }
}