package com.acme.cmdb.api.dto;

import com.acme.cmdb.model.app.AttrDefCmd;
import com.acme.cmdb.model.app.CreateTypeCmd;

import java.util.List;

/**
 * Request body of {@code POST /api/v1/models/types}.
 */
public record CreateTypeRequest(
        String code,
        String name,
        String parentCode,
        String icon,
        String description,
        List<AttrDefRequest> attrs) {

    public CreateTypeRequest {
        attrs = attrs == null ? List.of() : List.copyOf(attrs);
    }

    public CreateTypeCmd toCmd() {
        return new CreateTypeCmd(code, name, parentCode, icon, description,
                attrs.stream().map(AttrDefRequest::toCmd).toList());
    }
}