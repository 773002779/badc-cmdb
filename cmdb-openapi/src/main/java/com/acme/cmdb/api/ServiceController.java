package com.acme.cmdb.api;

import com.acme.cmdb.api.dto.ServiceUpdateRequest;
import com.acme.cmdb.common.error.CmdbException;
import com.acme.cmdb.common.error.ErrorCode;
import com.acme.cmdb.core.app.CursorPage;
import com.acme.cmdb.security.RequiresPermission;
import com.acme.cmdb.security.UserContext;
import com.acme.cmdb.serviceview.app.BlueprintNode;
import com.acme.cmdb.serviceview.app.ServiceBlueprint;
import com.acme.cmdb.serviceview.app.ServiceCatalogService;
import com.acme.cmdb.serviceview.app.ServiceDetail;
import com.acme.cmdb.serviceview.app.ServicePage;
import com.acme.cmdb.serviceview.app.ServiceQuery;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.UUID;

/**
 * Service catalogue and blueprint (M2-4).
 *
 * <p>Reads go through the service-view read model; edits go through
 * {@code CiWriteService} so RBAC, locks, optimistic versioning, history and
 * audit behave exactly like {@code PUT /cis/{id}}.</p>
 */
@RestController
@RequestMapping("/api/v1/services")
@RequiresPermission("svc:read")
public class ServiceController {

    private final ServiceCatalogService catalog;
    private final FieldMasker fieldMasker;

    public ServiceController(ServiceCatalogService catalog, FieldMasker fieldMasker) {
        this.catalog = catalog;
        this.fieldMasker = fieldMasker;
    }

    @GetMapping
    public ServicePage list(
            @RequestParam(name = "q", required = false) String keyword,
            @RequestParam(name = "env", required = false) String env,
            @RequestParam(name = "incomplete_only", defaultValue = "false") boolean incompleteOnly,
            @RequestParam(name = "cursor", required = false) String cursor,
            @RequestParam(name = "page_size", defaultValue = "20") int pageSize) {
        return catalog.list(new ServiceQuery(keyword, env, incompleteOnly),
                new CursorPage(cursor, pageSize));
    }

    @GetMapping("/{id}")
    public ServiceDetail get(@PathVariable String id) {
        return mask(catalog.detail(parseId(id)));
    }

    @PutMapping("/{id}")
    @RequiresPermission("svc:write")
    public ServiceDetail update(@PathVariable String id,
                                @RequestBody ServiceUpdateRequest request) {
        ServiceDetail updated = catalog.update(parseId(id),
                request.toCommand(UserContext.actor(), UserContext.requestId()));
        return mask(updated);
    }

    @GetMapping("/{id}/blueprint")
    public ServiceBlueprint blueprint(@PathVariable String id) {
        return catalog.blueprint(parseId(id));
    }

    @GetMapping("/{id}/cis")
    public List<BlueprintNode> cis(@PathVariable String id) {
        return catalog.cis(parseId(id));
    }

    private ServiceDetail mask(ServiceDetail detail) {
        return new ServiceDetail(detail.card(),
                fieldMasker.filter(ServiceCatalogService.SERVICE_TYPE, detail.attrs()),
                detail.tags(), detail.version());
    }

    private static UUID parseId(String raw) {
        try {
            return UUID.fromString(raw);
        } catch (IllegalArgumentException e) {
            throw new CmdbException(ErrorCode.NOT_FOUND, "Service not found: " + raw);
        }
    }
}
