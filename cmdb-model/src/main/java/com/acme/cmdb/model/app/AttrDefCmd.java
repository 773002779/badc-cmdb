package com.acme.cmdb.model.app;

import java.util.List;

/**
 * Command describing one attribute definition.
 *
 * @param code         attribute code, unique within the declaring CI type
 * @param name         display name (defaults to the code)
 * @param dataType     string/int/decimal/bool/datetime/enum/json (defaults to string)
 * @param required     whether the attribute must be set on every CI write
 * @param enumValues   allowed values when {@code dataType=enum}
 * @param defaultValue default value as plain JSON value
 * @param validator    regular expression applied to the string form
 * @param sensitive    whether the value is masked on read
 * @param authority    authoritative source (defaults to cloud_api)
 * @param searchable   whether the attribute is indexed for search
 * @param sortNo       ordering hint
 * @param description  optional description
 */
public record AttrDefCmd(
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

    public AttrDefCmd {
        enumValues = enumValues == null ? List.of() : List.copyOf(enumValues);
    }

    public AttrDefCmd(String code, String name, String dataType, boolean required) {
        this(code, name, dataType, required, List.of(), null, null, false, "manual", false, 0, null);
    }

    public static AttrDefCmd requiredString(String code, String name) {
        return new AttrDefCmd(code, name, "string", true);
    }

    public static AttrDefCmd optionalString(String code, String name) {
        return new AttrDefCmd(code, name, "string", false);
    }

    public static AttrDefCmd enumOf(String code, String name, boolean required, String... values) {
        return new AttrDefCmd(code, name, "enum", required, List.of(values), null, null,
                false, "manual", false, 0, null);
    }
}