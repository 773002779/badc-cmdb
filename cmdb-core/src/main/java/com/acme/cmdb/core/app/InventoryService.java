package com.acme.cmdb.core.app;

import com.acme.cmdb.common.error.CmdbException;
import com.acme.cmdb.common.error.ErrorCode;
import com.acme.cmdb.core.infra.InventoryMapper;
import com.acme.cmdb.model.app.ModelService;
import com.acme.cmdb.model.domain.AttrDef;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

/**
 * Builds the Ansible dynamic-inventory document (FR-API, API design 1.8).
 *
 * <p>Hosts are CIs of type {@code cloud_host/bare_metal/k8s_node/host} that
 * carry an address. Grouping is tag-driven because service attribution lives in
 * tags until the M2 service blueprint lands: {@code service} falls back to
 * {@code system} and finally {@code ungrouped}. Sensitive attributes are never
 * emitted in {@code hostvars}; field-level permission for inventory is an M3
 * item.</p>
 */
@Service
public class InventoryService {

    public static final int MAX_HOSTS = 5_000;

    private final InventoryMapper inventoryMapper;
    private final ModelService modelService;

    public InventoryService(InventoryMapper inventoryMapper, ModelService modelService) {
        this.inventoryMapper = inventoryMapper;
        this.modelService = modelService;
    }

    @Transactional(readOnly = true)
    public Map<String, Object> ansible(InventoryQuery query) {
        String groupBy = normalizeGroupBy(query.groupBy());
        int limit = query.limit() <= 0 ? InventoryQuery.DEFAULT_LIMIT
                : Math.min(query.limit(), MAX_HOSTS);
        TagFilter filter = parseTagFilter(query.tagFilter());
        String tagKey = InventoryQuery.GROUP_TAG.equals(groupBy)
                ? blankToDefault(query.tagKey(), "system") : null;

        List<InventoryHost> rows = inventoryMapper.findHosts(blankToNull(query.env()),
                filter == null ? null : filter.key(), filter == null ? null : filter.value(), limit);
        if (rows.size() > limit) {
            throw new CmdbException(ErrorCode.INVALID_REQUEST,
                    "Inventory exceeds " + MAX_HOSTS + " hosts; add filters or use an export job",
                    Map.of("limit", limit));
        }

        Map<String, Object> groups = new TreeMap<>();
        Map<String, Object> hostvars = new LinkedHashMap<>();
        Set<String> seenIps = new LinkedHashSet<>();
        for (InventoryHost host : rows) {
            String ip = blankToNull(host.ip());
            if (ip == null || !seenIps.add(ip)) {
                continue;
            }
            String group = groupOf(host, groupBy, tagKey);
            @SuppressWarnings("unchecked")
            Map<String, Object> entry = (Map<String, Object>) groups.computeIfAbsent(group,
                    key -> {
                        Map<String, Object> created = new LinkedHashMap<>();
                        created.put("hosts", new ArrayList<String>());
                        Map<String, Object> vars = new LinkedHashMap<>();
                        vars.put(switch (groupBy) {
                            case InventoryQuery.GROUP_ENV -> "env";
                            case InventoryQuery.GROUP_TAG -> tagKey;
                            default -> "service_code";
                        }, key);
                        created.put("vars", vars);
                        return created;
                    });
            @SuppressWarnings("unchecked")
            List<String> hosts = (List<String>) entry.get("hosts");
            hosts.add(ip);
            if (query.includeHostvars()) {
                hostvars.put(ip, hostvars(host));
            }
        }

        Map<String, Object> result = new LinkedHashMap<>(groups);
        if (query.includeHostvars()) {
            // Ansible accepts _meta anywhere, but keeping it last reads better in YAML.
            result.put("_meta", Map.of("hostvars", hostvars));
        }
        return result;
    }

    private Map<String, Object> hostvars(InventoryHost host) {
        Map<String, Object> vars = new LinkedHashMap<>();
        vars.put("ci_id", host.id().toString());
        vars.put("name", host.name());
        vars.put("type", host.typeCode());
        vars.put("status", host.status());
        vars.put("env", host.env());
        vars.put("owner_id", host.ownerId());
        vars.put("org_unit_id", host.orgUnitId());
        Set<String> sensitive = sensitiveCodes(host.typeCode());
        host.attrs().forEach((key, value) -> {
            if (!sensitive.contains(key)) {
                vars.put(key, value);
            }
        });
        host.tags().forEach((key, value) -> vars.put("tag_" + key, value));
        return vars;
    }

    private Set<String> sensitiveCodes(String typeCode) {
        try {
            return modelService.attrsOf(modelService.getType(typeCode).id()).stream()
                    .filter(AttrDef::sensitive)
                    .map(AttrDef::code)
                    .collect(java.util.stream.Collectors.toCollection(LinkedHashSet::new));
        } catch (CmdbException e) {
            return Set.of();
        }
    }

    private static String groupOf(InventoryHost host, String groupBy, String tagKey) {
        return switch (groupBy) {
            case InventoryQuery.GROUP_ENV -> blankToDefault(host.env(), "unknown");
            case InventoryQuery.GROUP_TAG -> blankToDefault(host.tags().get(tagKey), "ungrouped");
            default -> {
                String service = host.tags().get("service");
                if (service == null) {
                    service = host.tags().get("system");
                }
                yield blankToDefault(service, "ungrouped");
            }
        };
    }

    private static String normalizeGroupBy(String groupBy) {
        String value = groupBy == null ? InventoryQuery.GROUP_SERVICE : groupBy.trim();
        return switch (value) {
            case InventoryQuery.GROUP_SERVICE, InventoryQuery.GROUP_ENV,
                 InventoryQuery.GROUP_TAG -> value;
            default -> throw new CmdbException(ErrorCode.INVALID_REQUEST,
                    "group_by must be service, env or tag: " + value);
        };
    }

    /** Accepts {@code key:value} (API design) and {@code key=value} (CLI convenience). */
    private static TagFilter parseTagFilter(String raw) {
        String value = blankToNull(raw);
        if (value == null) {
            return null;
        }
        int separator = value.indexOf(':');
        if (separator <= 0) {
            separator = value.indexOf('=');
        }
        if (separator <= 0 || separator == value.length() - 1) {
            throw new CmdbException(ErrorCode.INVALID_REQUEST,
                    "tag must be 'key:value': " + raw);
        }
        return new TagFilter(value.substring(0, separator).trim(),
                value.substring(separator + 1).trim());
    }

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value;
    }

    private static String blankToDefault(String value, String fallback) {
        return value == null || value.isBlank() ? fallback : value;
    }

    private record TagFilter(String key, String value) {
    }
}