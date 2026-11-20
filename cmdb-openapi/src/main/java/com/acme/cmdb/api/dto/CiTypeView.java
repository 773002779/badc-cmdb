package com.acme.cmdb.api.dto;

import java.util.List;

/**
 * Response view of a CI type.
 *
 * @param attrs effective attributes; empty in the collection endpoint and
 *              populated (including inherited ones) in the detail and create
 *              responses
 */
public record CiTypeView(
        long id,
        String code,
        String name,
        String parentCode,
        int level,
        boolean enabled,
        int schemaVersion,
        String icon,
        String description,
        List<AttrDefView> attrs) {

    public CiTypeView {
        attrs = attrs == null ? List.of() : List.copyOf(attrs);
    }
}