package com.acme.cmdb.api.dto;

import java.util.List;

/**
 * Response view of one attribute definition.
 *
 * @param inherited           true when the attribute was declared by an ancestor type
 * @param declaredByTypeCode  code of the type that declared the attribute
 */
public record AttrDefView(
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
        String description,
        long ciTypeId,
        String declaredByTypeCode,
        boolean inherited) {
}