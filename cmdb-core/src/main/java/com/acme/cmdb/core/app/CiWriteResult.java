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
 * @param changes       field-level changes applied by this call
 */
public record CiWriteResult(
        UUID ciId,
        boolean created,
        long version,
        List<String> skippedLocked,
        List<String> conflicts,
        List<Change> changes) {

    public CiWriteResult {
        skippedLocked = skippedLocked == null ? List.of() : List.copyOf(skippedLocked);
        conflicts = conflicts == null ? List.of() : List.copyOf(conflicts);
        changes = changes == null ? List.of() : List.copyOf(changes);
    }

    /**
     * One field-level change; the JSON shape is {@code {field, before, after}}.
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
}