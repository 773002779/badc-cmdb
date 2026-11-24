package com.acme.cmdb.core.app;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Outcome of one {@link CiWriteService#write(CiWriteCommand)} call.
 *
 * <p>An idempotent write that changes nothing returns {@code created=false} with
 * the <em>unchanged</em> version, an empty change list and no history/outbox
 * side effects.</p>
 *
 * @param created       true when this call inserted the CI
 * @param version       resulting optimistic-lock version
 * @param skippedLocked attribute codes skipped because a human locked them and
 *                      the writer was not {@code manual}
 * @param conflicts     attribute codes that produced an open reconciliation
 *                      conflict (the stored value was kept)
 * @param changes       field-level data changes applied by this call; lock
 *                      changes are <em>never</em> mixed in here (review NB1)
 * @param lockChanges   lock additions/removals caused by this call, empty when
 *                      none; the same delta is carried by the {@code locks}
 *                      array of the {@code ci.updated} event payload and, for
 *                      skips/locks, by the {@code ci.lock} audit entry
 */
public record CiWriteResult(
        UUID ciId,
        boolean created,
        long version,
        List<String> skippedLocked,
        List<String> conflicts,
        List<Change> changes,
        List<LockChange> lockChanges) {

    public CiWriteResult {
        skippedLocked = skippedLocked == null ? List.of() : List.copyOf(skippedLocked);
        conflicts = conflicts == null ? List.of() : List.copyOf(conflicts);
        changes = changes == null ? List.of() : List.copyOf(changes);
        lockChanges = lockChanges == null ? List.of() : List.copyOf(lockChanges);
    }

    /**
     * One field-level data change; the JSON shape is {@code {field, before, after}}.
     * Attribute fields are named {@code attrs.<code>}, tag fields
     * {@code tags.<key>}, and core fields keep their bare name ({@code name}).
     */
    public record Change(String field, Object before, Object after) {

        public Map<String, Object> toJson() {
            Map<String, Object> json = new LinkedHashMap<>();
            json.put("field", field);
            json.put("before", before);
            json.put("after", after);
            return json;
        }
    }

    /**
     * One lock change; the JSON shape is {@code {code, action}} with action
     * {@code add} or {@code remove} (review NB1).
     */
    public record LockChange(String code, String action) {

        public static final String ADD = "add";
        public static final String REMOVE = "remove";

        public Map<String, Object> toJson() {
            Map<String, Object> json = new LinkedHashMap<>();
            json.put("code", code);
            json.put("action", action);
            return json;
        }
    }
}