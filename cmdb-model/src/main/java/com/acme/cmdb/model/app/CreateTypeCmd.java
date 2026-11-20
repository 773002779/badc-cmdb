package com.acme.cmdb.model.app;

import java.util.List;

/**
 * Command to create a CI type together with its declared attributes.
 *
 * @param code        unique machine-readable code
 * @param name        display name
 * @param parentCode  optional parent type code (single inheritance)
 * @param icon        optional icon key
 * @param description optional description
 * @param attrs       attributes declared directly on this type
 */
public record CreateTypeCmd(
        String code,
        String name,
        String parentCode,
        String icon,
        String description,
        List<AttrDefCmd> attrs) {

    public CreateTypeCmd {
        attrs = attrs == null ? List.of() : List.copyOf(attrs);
    }

    public CreateTypeCmd(String code, String name) {
        this(code, name, null, null, null, List.of());
    }

    public CreateTypeCmd(String code, String name, String parentCode, List<AttrDefCmd> attrs) {
        this(code, name, parentCode, null, null, attrs);
    }
}