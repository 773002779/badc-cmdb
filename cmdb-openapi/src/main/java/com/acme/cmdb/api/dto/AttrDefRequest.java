package com.acme.cmdb.api.dto;

import com.acme.cmdb.model.app.AttrDefCmd;

import java.util.List;

/**
 * Request body of one attribute definition inside
 * {@code POST /api/v1/models/types}.
 */
public record AttrDefRequest(
        String code,
        String name,
        String dataType,
        boolean required,
        List<String> enumValues,
        Object defaultValue,
        String validator,
        boolean sensitive,
        String authority,
        boolean searchable,
        int sortNo,
        String description) {

    public AttrDefRequest {
        enumValues = enumValues == null ? List.of() : List.copyOf(enumValues);
    }

    public AttrDefCmd toCmd() {
        return new AttrDefCmd(code, name, dataType, required, enumValues, defaultValue,
                validator, sensitive, authority, searchable, sortNo, description);
    }
}