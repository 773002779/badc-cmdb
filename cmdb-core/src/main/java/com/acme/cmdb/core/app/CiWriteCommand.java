package com.acme.cmdb.core.app;

import com.acme.cmdb.core.domain.Candidate;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Input of {@link CiWriteService#write(CiWriteCommand)} - the single write path
 * every collector, importer and API must use.
 *
 * <p>The first eight components are the contract of the implementation plan:
 * {@code source, typeCode, uniqueKey, name, attrs, tags, operator, lockAttrs}.
 * Two optional components were added because the write path cannot express them
 * any other way:</p>
 * <ul>
 *   <li>{@code expectedVersion} - the {@code If-Match} version of an update; a
 *       mismatch throws {@code CMDB-4120} (design 8.3 decision, API design 0.1);</li>
 *   <li>{@code candidates} - additional co-observed values per attribute code
 *       (for example cloud API and Agent values of the same reconciliation
 *       round). The authority resolution of design 4.2 operates on a candidate
 *       <em>list</em>, so a conflict ("two candidates still disagree") can only
 *       be reproduced when more than one observation is passed in.</li>
 * </ul>
 *
 * <p>{@code attrs} is a merge patch for updates: an attribute whose value is
 * {@code null} is removed. {@code tags} behave the same way: {@code null}
 * removes the tag, any other value upserts it.</p>
 *
 * @param source   cloud_api/agent/manual/import/api
 * @param typeCode CI type code known to the meta model
 * @param uniqueKey normalized identity; see {@link UniqueKeyBuilder}
 * @param name     display name (required on create)
 * @param attrs    attribute payload, merged into the existing attributes
 * @param tags     tag payload, merged into the existing tags
 * @param operator human or system actor recorded in history/attr history/locks
 * @param lockAttrs attributes to lock; only a {@code manual} write may lock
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
        Map<String, List<Candidate>> candidates) {

    public CiWriteCommand {
        attrs = attrs == null ? new LinkedHashMap<>() : new LinkedHashMap<>(attrs);
        tags = tags == null ? new LinkedHashMap<>() : new LinkedHashMap<>(tags);
        lockAttrs = lockAttrs == null ? List.of() : List.copyOf(lockAttrs);
        if (candidates == null) {
            candidates = Map.of();
        } else {
            Map<String, List<Candidate>> copy = new LinkedHashMap<>();
            candidates.forEach((code, list) ->
                    copy.put(code, list == null ? List.of() : List.copyOf(list)));
            candidates = java.util.Collections.unmodifiableMap(copy);
        }
    }

    /** The eight-component contract, without an optimistic-lock version or extra candidates. */
    public static CiWriteCommand of(String source, String typeCode, String uniqueKey, String name,
                                    Map<String, Object> attrs, Map<String, String> tags,
                                    String operator, List<String> lockAttrs) {
        return new CiWriteCommand(source, typeCode, uniqueKey, name, attrs, tags, operator,
                lockAttrs, null, Map.of());
    }

    public static CiWriteCommand of(String source, String typeCode, String uniqueKey, String name,
                                    Map<String, Object> attrs) {
        return of(source, typeCode, uniqueKey, name, attrs, Map.of(), null, List.of());
    }

    public CiWriteCommand withTags(Map<String, String> newTags) {
        return new CiWriteCommand(source, typeCode, uniqueKey, name, attrs, newTags, operator,
                lockAttrs, expectedVersion, candidates);
    }

    public CiWriteCommand withLockAttrs(List<String> newLockAttrs) {
        return new CiWriteCommand(source, typeCode, uniqueKey, name, attrs, tags, operator,
                newLockAttrs, expectedVersion, candidates);
    }

    public CiWriteCommand withExpectedVersion(Long newExpectedVersion) {
        return new CiWriteCommand(source, typeCode, uniqueKey, name, attrs, tags, operator,
                lockAttrs, newExpectedVersion, candidates);
    }

    public CiWriteCommand withCandidates(Map<String, List<Candidate>> newCandidates) {
        return new CiWriteCommand(source, typeCode, uniqueKey, name, attrs, tags, operator,
                lockAttrs, expectedVersion, newCandidates);
    }

    /** Convenience for tests/collectors: one candidate for one attribute. */
    public static Map<String, List<Candidate>> candidateMap(String attrCode, Candidate... values) {
        Map<String, List<Candidate>> map = new LinkedHashMap<>();
        map.put(attrCode, new ArrayList<>(List.of(values)));
        return map;
    }
}