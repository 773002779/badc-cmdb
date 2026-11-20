package com.acme.cmdb.model.domain;

import java.util.List;

/**
 * Definition of one attribute of a CI type.
 *
 * <p>Attribute definitions are owned by exactly one CI type
 * ({@link #ciTypeId()}); a subtype sees the attributes of its whole inheritance
 * chain and may override an inherited definition by re-declaring the same
 * {@link #code()}.</p>
 *
 * @param id           surrogate key ({@code null} before insert)
 * @param ciTypeId     owning CI type
 * @param code         attribute code, unique per CI type
 * @param name         display name
 * @param dataType     one of {@code string/int/decimal/bool/datetime/enum/json}
 * @param required     whether a value must be supplied on CI write
 * @param enumValues   allowed values for {@code dataType=enum}
 * @param defaultValue default value as plain JSON value
 * @param validator    regular expression the string form must match
 * @param sensitive    whether the value is masked in read APIs
 * @param authority    authoritative source: cloud_api/agent/manual/import/api
 * @param searchable   whether the attribute is indexed for search
 * @param sortNo       ordering hint used by UIs
 * @param description  free-form description
 */
public record AttrDef(
        Long id,
        long ciTypeId,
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

    public static final String TYPE_STRING = "string";
    public static final String TYPE_INT = "int";
    public static final String TYPE_DECIMAL = "decimal";
    public static final String TYPE_BOOL = "bool";
    public static final String TYPE_DATETIME = "datetime";
    public static final String TYPE_ENUM = "enum";
    public static final String TYPE_JSON = "json";

    public AttrDef {
        enumValues = enumValues == null ? List.of() : List.copyOf(enumValues);
    }

    /** Returns the same definition bound to another owning CI type (used after the type got its id). */
    public AttrDef withCiTypeId(long typeId) {
        return new AttrDef(id, typeId, code, name, dataType, required, enumValues, defaultValue,
                validator, sensitive, authority, searchable, sortNo, description);
    }
}