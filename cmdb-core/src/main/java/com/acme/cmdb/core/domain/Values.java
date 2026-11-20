package com.acme.cmdb.core.domain;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;

import java.math.BigDecimal;
import java.time.temporal.TemporalAccessor;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * JSON helpers shared by the write path.
 *
 * <p>The values read back from a {@code jsonb} column and the values supplied by
 * a collector may use different Java types ({@code Integer}, {@code Long},
 * {@code BigDecimal}, {@code Instant}) while being the same JSON value. Before
 * the write service decides "did this attribute really change?" both sides are
 * canonicalized: numbers become their plain decimal form without trailing
 * zeros, temporal values become ISO-8601 strings, object keys are sorted and
 * collections keep their order. String and number shapes are tagged so
 * {@code "1"} and {@code 1} never compare equal.</p>
 *
 * <p>{@link #toJson(Object)} is the single serializer of the persistence layer:
 * it converts temporal values to ISO-8601 strings <em>before</em> Jackson sees
 * them, so the mappers do not need the JavaTime module (review fix I2).</p>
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
            return JSON.writeValueAsString(canonicalValue(value));
        } catch (JsonProcessingException e) {
            throw new IllegalArgumentException("Cannot canonicalize value: " + value, e);
        }
    }

    /** Serializes a value as JSON, converting temporals to ISO-8601 strings. */
    public static String toJson(Object value) {
        if (value == null) {
            return null;
        }
        try {
            return JSON.writeValueAsString(jsonValue(value));
        } catch (JsonProcessingException e) {
            throw new IllegalArgumentException("Cannot serialize value as JSON: " + value, e);
        }
    }

    /** Recursively converts a value into its JSON storage shape (temporals become ISO strings). */
    public static Object jsonValue(Object value) {
        if (value == null) {
            return null;
        }
        if (value instanceof TemporalAccessor temporal) {
            return temporal.toString();
        }
        if (value instanceof Map<?, ?> map) {
            Map<String, Object> copy = new java.util.LinkedHashMap<>();
            for (Map.Entry<?, ?> entry : map.entrySet()) {
                copy.put(String.valueOf(entry.getKey()), jsonValue(entry.getValue()));
            }
            return copy;
        }
        if (value instanceof Collection<?> collection) {
            List<Object> copy = new ArrayList<>(collection.size());
            for (Object element : collection) {
                copy.add(jsonValue(element));
            }
            return copy;
        }
        return value;
    }

    private static Object canonicalValue(Object value) {
        if (value == null) {
            return null;
        }
        if (value instanceof Number number) {
            try {
                return "n:" + new BigDecimal(number.toString()).stripTrailingZeros().toPlainString();
            } catch (NumberFormatException e) {
                return "n:" + number;
            }
        }
        if (value instanceof TemporalAccessor temporal) {
            // A temporal value and its ISO-8601 string are the same JSON value:
            // an Instant supplied again must not look like a change after the
            // jsonb round trip.
            return "s:" + temporal;
        }
        if (value instanceof Map<?, ?> map) {
            Map<String, Object> normalized = new TreeMap<>();
            for (Map.Entry<?, ?> entry : map.entrySet()) {
                normalized.put(String.valueOf(entry.getKey()), canonicalValue(entry.getValue()));
            }
            return normalized;
        }
        if (value instanceof Collection<?> collection) {
            List<Object> normalized = new ArrayList<>(collection.size());
            for (Object element : collection) {
                normalized.add(canonicalValue(element));
            }
            return normalized;
        }
        if (value instanceof Boolean bool) {
            return "b:" + bool;
        }
        return "s:" + value;
    }
}