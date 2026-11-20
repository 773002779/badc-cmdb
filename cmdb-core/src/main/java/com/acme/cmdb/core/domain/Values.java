package com.acme.cmdb.core.domain;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * Canonical comparison of JSON attribute values.
 *
 * <p>The values read back from a {@code jsonb} column and the values supplied by
 * a collector may use different Java number types ({@code Integer},
 * {@code Long}, {@code BigDecimal}) while being the same JSON value. Before the
 * write service decides "did this attribute really change?" both sides are
 * normalized: numbers become their plain decimal form without trailing zeros,
 * object keys are sorted and collections keep their order.</p>
 */
public final class Values {

    private static final ObjectMapper JSON = new ObjectMapper()
            .configure(SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS, true);

    private Values() {
    }

    /** True when both values are the same JSON value ({@code null} equals {@code null}). */
    public static boolean sameValue(Object left, Object right) {
        return canonical(left).equals(canonical(right));
    }

    /** Canonical JSON text used for equality checks. */
    public static String canonical(Object value) {
        try {
            return JSON.writeValueAsString(normalize(value));
        } catch (JsonProcessingException e) {
            throw new IllegalArgumentException("Cannot canonicalize value: " + value, e);
        }
    }

    private static Object normalize(Object value) {
        if (value == null) {
            return null;
        }
        if (value instanceof Number number) {
            try {
                return new BigDecimal(number.toString()).stripTrailingZeros().toPlainString();
            } catch (NumberFormatException e) {
                return number.toString();
            }
        }
        if (value instanceof Map<?, ?> map) {
            Map<String, Object> normalized = new TreeMap<>();
            for (Map.Entry<?, ?> entry : map.entrySet()) {
                normalized.put(String.valueOf(entry.getKey()), normalize(entry.getValue()));
            }
            return normalized;
        }
        if (value instanceof Collection<?> collection) {
            List<Object> normalized = new ArrayList<>(collection.size());
            for (Object element : collection) {
                normalized.add(normalize(element));
            }
            return normalized;
        }
        if (value instanceof CharSequence || value instanceof Boolean) {
            return value.toString();
        }
        return String.valueOf(value);
    }
}