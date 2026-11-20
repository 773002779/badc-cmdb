package com.acme.cmdb.core.app;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Input of {@link CiWriteService#write(CiWriteCommand)} - the single write path
 * every collector, importer and API must use.
 *
 * <p>The first eight components are the contract of the implementation plan:
 * {@code source, typeCode, uniqueKey, name, attrs, tags, operator, lockAttrs}.
 * The remaining components are the additions requested by review round 1:</p>
 * <ul>
 *   <li>{@code expectedVersion} - the {@code If-Match} version of an update; a
 *       mismatch throws {@code CMDB-4120};</li>
 *   <li>{@code status, env, ownerId, orgUnitId} - the CI core columns; they take
 *       part in change detection, version bumps, history and audit;</li>
 *   <li>{@code requestId} - the caller/batch id persisted into
 *       {@code ci_attr_version.request_id} and {@code ci_history.request_id}
 *       (Task 7 passes its batch id).</li>
 * </ul>
 *
 * <p>Co-observed candidate values are deliberately <strong>not</strong> part of
 * this record: an HTTP caller must never be able to fabricate another source's
 * observation. {@link CiWriteService} exposes a package-private overload for
 * the reconciler/collector layer and the tests.</p>
 *
 * <p>{@code attrs} is a merge patch for updates: an attribute whose value is
 * {@code null} is removed. Only attribute codes declared by the CI type are
 * accepted (strict mode, {@code CMDB-4220}); {@code tags} behave like a merge
 * patch as well ({@code null} removes the tag). {@code lockAttrs} accepts both
 * declared attribute codes and the core column names
 * ({@code name/status/env/owner_id/org_unit_id}).</p>
 */
public record CiWriteCommand(
        String source,
        String typeCode,
        String uniqueKey,
        String name,
        Map<String, Object> attrs,
        Map<String, String> tags,
        String operator,
        List<String> lockAttrs,
        Long expectedVersion,
        String status,
        String env,
        Long ownerId,
        Long orgUnitId,
        String requestId) {

    public CiWriteCommand {
        attrs = attrs == null ? new LinkedHashMap<>() : new LinkedHashMap<>(attrs);
        tags = tags == null ? new LinkedHashMap<>() : new LinkedHashMap<>(tags);
        lockAttrs = lockAttrs == null ? List.of() : List.copyOf(lockAttrs);
    }

    /** The eight-component contract, without the review-round additions. */
    public static CiWriteCommand of(String source, String typeCode, String uniqueKey, String name,
                                    Map<String, Object> attrs, Map<String, String> tags,
                                    String operator, List<String> lockAttrs) {
        return new CiWriteCommand(source, typeCode, uniqueKey, name, attrs, tags, operator,
                lockAttrs, null, null, null, null, null, null);
    }

    public static CiWriteCommand of(String source, String typeCode, String uniqueKey, String name,
                                    Map<String, Object> attrs) {
        return of(source, typeCode, uniqueKey, name, attrs, Map.of(), null, List.of());
    }

    public CiWriteCommand withTags(Map<String, String> newTags) {
        return new CiWriteCommand(source, typeCode, uniqueKey, name, attrs, newTags, operator,
                lockAttrs, expectedVersion, status, env, ownerId, orgUnitId, requestId);
    }

    public CiWriteCommand withLockAttrs(List<String> newLockAttrs) {
        return new CiWriteCommand(source, typeCode, uniqueKey, name, attrs, tags, operator,
                newLockAttrs, expectedVersion, status, env, ownerId, orgUnitId, requestId);
    }

    public CiWriteCommand withExpectedVersion(Long newExpectedVersion) {
        return new CiWriteCommand(source, typeCode, uniqueKey, name, attrs, tags, operator,
                lockAttrs, newExpectedVersion, status, env, ownerId, orgUnitId, requestId);
    }

    public CiWriteCommand withName(String newName) {
        return new CiWriteCommand(source, typeCode, uniqueKey, newName, attrs, tags, operator,
                lockAttrs, expectedVersion, status, env, ownerId, orgUnitId, requestId);
    }

    public CiWriteCommand withStatus(String newStatus) {
        return new CiWriteCommand(source, typeCode, uniqueKey, name, attrs, tags, operator,
                lockAttrs, expectedVersion, newStatus, env, ownerId, orgUnitId, requestId);
    }

    public CiWriteCommand withEnv(String newEnv) {
        return new CiWriteCommand(source, typeCode, uniqueKey, name, attrs, tags, operator,
                lockAttrs, expectedVersion, status, newEnv, ownerId, orgUnitId, requestId);
    }

    public CiWriteCommand withOwnerId(Long newOwnerId) {
        return new CiWriteCommand(source, typeCode, uniqueKey, name, attrs, tags, operator,
                lockAttrs, expectedVersion, status, env, newOwnerId, orgUnitId, requestId);
    }

    public CiWriteCommand withOrgUnitId(Long newOrgUnitId) {
        return new CiWriteCommand(source, typeCode, uniqueKey, name, attrs, tags, operator,
                lockAttrs, expectedVersion, status, env, ownerId, newOrgUnitId, requestId);
    }

    public CiWriteCommand withRequestId(String newRequestId) {
        return new CiWriteCommand(source, typeCode, uniqueKey, name, attrs, tags, operator,
                lockAttrs, expectedVersion, status, env, ownerId, orgUnitId, newRequestId);
    }

    public CiWriteCommand withAttrs(Map<String, Object> newAttrs) {
        return new CiWriteCommand(source, typeCode, uniqueKey, name, newAttrs, tags, operator,
                lockAttrs, expectedVersion, status, env, ownerId, orgUnitId, requestId);
    }
}