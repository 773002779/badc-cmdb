package com.acme.cmdb.api;

import com.acme.cmdb.api.dto.AttrDefView;
import com.acme.cmdb.api.dto.CiTypeView;
import com.acme.cmdb.api.dto.CreateRelTypeRequest;
import com.acme.cmdb.api.dto.CreateTypeRequest;
import com.acme.cmdb.api.dto.RelTypeView;
import com.acme.cmdb.api.dto.ValidateRequest;
import com.acme.cmdb.api.dto.ValidateResponse;
import com.acme.cmdb.model.app.ModelService;
import com.acme.cmdb.model.domain.AttrDef;
import com.acme.cmdb.model.domain.CiType;
import com.acme.cmdb.model.domain.RelType;
import com.acme.cmdb.security.RequiresPermission;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * Meta-model administration API.
 *
 * <p>Authentication is intentionally absent for M1; task 10 adds it. Errors are
 * rendered by {@link GlobalExceptionHandler} as {@code ApiError}.</p>
 */
@RestController
@RequestMapping("/api/v1/models")
@RequiresPermission("model:read")
public class ModelController {

    private final ModelService modelService;

    public ModelController(ModelService modelService) {
        this.modelService = modelService;
    }

    @PostMapping("/types")
    @RequiresPermission("model:write")
    @ResponseStatus(HttpStatus.CREATED)
    public CiTypeView createType(@RequestBody CreateTypeRequest request) {
        CiType type = modelService.createType(request.toCmd());
        return view(type, modelService.attrsOf(type.id()), typeCodes());
    }

    @GetMapping("/types")
    public List<CiTypeView> listTypes() {
        Map<Long, String> typeCodes = typeCodes();
        return modelService.listTypes().stream()
                .map(type -> view(type, List.of(), typeCodes))
                .toList();
    }

    /** Returns the type together with its effective (inherited + declared) attributes. */
    @GetMapping("/types/{code}")
    public CiTypeView getType(@PathVariable String code) {
        CiType type = modelService.getType(code);
        return view(type, modelService.attrsOf(type.id()), typeCodes());
    }

    @PostMapping("/rel-types")
    @RequiresPermission("model:write")
    @ResponseStatus(HttpStatus.CREATED)
    public RelTypeView createRelType(@RequestBody CreateRelTypeRequest request) {
        RelType relType = modelService.createRelType(request.toCmd());
        return view(relType, typeCodes());
    }

    @GetMapping("/rel-types")
    public List<RelTypeView> listRelTypes() {
        Map<Long, String> typeCodes = typeCodes();
        return modelService.listRelTypes().stream()
                .map(relType -> view(relType, typeCodes))
                .toList();
    }

    @PostMapping("/validate")
    @RequiresPermission("model:write")
    public ValidateResponse validate(@RequestBody ValidateRequest request) {
        modelService.validate(request.typeCode(), request.attrs());
        return new ValidateResponse(true, request.typeCode());
    }

    private Map<Long, String> typeCodes() {
        return modelService.listTypes().stream()
                .collect(Collectors.toMap(CiType::id, CiType::code, (left, right) -> left));
    }

    private static CiTypeView view(CiType type, List<AttrDef> attrs, Map<Long, String> typeCodes) {
        List<AttrDefView> attrViews = attrs.stream()
                .map(attr -> view(attr, type.code(), typeCodes))
                .toList();
        return new CiTypeView(type.id(), type.code(), type.name(),
                type.parentId() == null ? null : typeCodes.get(type.parentId()),
                type.level(), type.enabled(), type.schemaVersion(), type.icon(),
                type.description(), attrViews);
    }

    private static AttrDefView view(AttrDef attr, String requestedTypeCode, Map<Long, String> typeCodes) {
        String declaredBy = typeCodes.get(attr.ciTypeId());
        return new AttrDefView(attr.code(), attr.name(), attr.dataType(), attr.required(),
                attr.enumValues(), attr.defaultValue(), attr.validator(), attr.sensitive(),
                attr.authority(), attr.searchable(), attr.sortNo(), attr.description(),
                attr.ciTypeId(), declaredBy,
                !requestedTypeCode.equals(declaredBy));
    }

    private static RelTypeView view(RelType relType, Map<Long, String> typeCodes) {
        return new RelTypeView(relType.id(), relType.code(), relType.name(),
                relType.srcTypeId() == null ? null : typeCodes.get(relType.srcTypeId()),
                relType.dstTypeId() == null ? null : typeCodes.get(relType.dstTypeId()),
                relType.direction(), relType.cardinality(), relType.impactEdge(),
                relType.weight(), relType.description());
    }
}