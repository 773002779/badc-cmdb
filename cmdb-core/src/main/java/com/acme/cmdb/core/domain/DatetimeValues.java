package com.acme.cmdb.core.domain;

import java.time.DateTimeException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.time.temporal.TemporalAccessor;
import java.util.Optional;

/**
 * Parsing and canonicalization of {@code datetime} attribute values (review N6).
 *
 * <p>Equality of datetime attributes is defined on the <em>instant</em>, not on
 * the text form: {@code 2026-10-19T13:20:00Z},
 * {@code 2026-10-19T13:20:00+00:00} and a zoneless
 * {@code 2026-10-19T13:20:00} (treated as UTC) all denote the same value. The
 * stored form is canonicalized to {@link Instant#toString()}, so the jsonb
 * value never flips between {@code Z}, offsets or zoneless text.</p>
 */
public final class DatetimeValues {

    private DatetimeValues() {
    }

    /** Parses any accepted datetime shape; empty when the value is not a datetime. */
    public static Optional<Instant> parse(Object value) {
        if (value == null) {
            return Optional.empty();
        }
        if (value instanceof Instant instant) {
            return Optional.of(instant);
        }
        if (value instanceof OffsetDateTime offsetDateTime) {
            return Optional.of(offsetDateTime.toInstant());
        }
        if (value instanceof ZonedDateTime zonedDateTime) {
            return Optional.of(zonedDateTime.toInstant());
        }
        if (value instanceof LocalDateTime localDateTime) {
            return Optional.of(localDateTime.toInstant(ZoneOffset.UTC));
        }
        if (value instanceof LocalDate localDate) {
            return Optional.of(localDate.atStartOfDay(ZoneOffset.UTC).toInstant());
        }
        if (!(value instanceof CharSequence) && !(value instanceof TemporalAccessor)) {
            return Optional.empty();
        }
        String text = value.toString().trim();
        if (text.isEmpty()) {
            return Optional.empty();
        }
        try {
            return Optional.of(Instant.parse(text));
        } catch (DateTimeException ignored) {
            // try the next accepted ISO-8601 shape
        }
        try {
            return Optional.of(OffsetDateTime.parse(text).toInstant());
        } catch (DateTimeException ignored) {
            // no offset
        }
        try {
            return Optional.of(ZonedDateTime.parse(text).toInstant());
        } catch (DateTimeException ignored) {
            // no zone id
        }
        try {
            return Optional.of(LocalDateTime.parse(text).toInstant(ZoneOffset.UTC));
        } catch (DateTimeException ignored) {
            // no time component
        }
        try {
            return Optional.of(LocalDate.parse(text).atStartOfDay(ZoneOffset.UTC).toInstant());
        } catch (DateTimeException ignored) {
            return Optional.empty();
        }
    }

    /**
     * Canonical storage form: {@code Instant.toString()} when the value is a
     * datetime, otherwise the value unchanged (so a malformed value keeps its
     * raw form and is handled by the meta-model validation).
     */
    public static Object canonical(Object value) {
        return parse(value).map(instant -> (Object) instant.toString()).orElse(value);
    }
}