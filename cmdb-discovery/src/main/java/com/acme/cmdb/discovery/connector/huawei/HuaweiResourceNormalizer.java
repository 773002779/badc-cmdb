package com.acme.cmdb.discovery.connector.huawei;

import com.acme.cmdb.discovery.spi.CollectContext;
import com.acme.cmdb.discovery.spi.RawRelation;
import com.acme.cmdb.discovery.spi.RawResource;
import com.fasterxml.jackson.databind.JsonNode;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

/**
 * Maps Huawei Cloud response shapes to the unified meta model.
 *
 * <p>Field loss is normal: a missing {@code spec}/{@code image} becomes
 * {@code "unknown"} instead of throwing (review focus 1). A resource without a
 * stable id is skipped. Provider statuses are mapped to the seeded enum
 * {@code running/stopped/error}. EIP bindings become candidate
 * {@code CONNECTS_TO} relations.</p>
 */
public class HuaweiResourceNormalizer {

    public static final String UNKNOWN = "unknown";

    private static final Map<String, String> CI_TYPES = Map.of(
            "ecs", "cloud_host",
            "vpc", "vpc",
            "subnet", "subnet",
            "eip", "eip",
            "evs", "cloud_disk",
            "rds", "rds",
            "elb", "load_balancer",
            "sg", "security_group");

    public Optional<RawResource> normalize(String huaweiType, JsonNode node, CollectContext ctx) {
        String ciType = CI_TYPES.get(huaweiType);
        if (ciType == null) {
            return Optional.empty();
        }
        String id = text(node, "id", "instance_id", "vpc_id", "subnet_id", "eip_id", "disk_id",
                "lb_id", "sg_id");
        if (id == null) {
            return Optional.empty();
        }
        String region = ctx.region();
        String account = ctx.account();
        String name = text(node, "name", "display_name");
        Map<String, Object> attrs = new LinkedHashMap<>();
        List<RawRelation> relations = new ArrayList<>();

        switch (huaweiType) {
            case "ecs" -> normalizeEcs(node, id, attrs, relations);
            case "vpc" -> {
                attrs.put("vpc_id", id);
                attrs.put("cidr", unknown(text(node, "cidr")));
                attrs.put("region", region);
            }
            case "subnet" -> {
                attrs.put("subnet_id", id);
                attrs.put("cidr", unknown(text(node, "cidr")));
                attrs.put("zone", unknown(text(node, "availability_zone")));
                attrs.put("vpc_id", unknown(text(node, "vpc_id")));
            }
            case "eip" -> {
                attrs.put("eip_id", id);
                attrs.put("address", unknown(text(node, "publicip_address", "public_ip_address")));
                // The adapter resolves Huawei's port_id to the bound instance;
                // use the resolved id only, never the raw port id (a dangling
                // edge would otherwise appear for unbound or ELB-backed EIPs).
                String boundTo = text(node, "instance_id", "bound_to");
                attrs.put("bound_to", unknown(boundTo));
                if (boundTo != null) {
                    relations.add(RawRelation.of("CONNECTS_TO", "eip", id, "cloud_host", boundTo));
                }
            }
            case "evs" -> {
                attrs.put("disk_id", id);
                attrs.put("size_gb", node.path("size").asInt(0));
                String volumeType = text(node, "volume_type");
                attrs.put("disk_type", volumeType == null ? UNKNOWN
                        : volumeType.toLowerCase(Locale.ROOT));
                JsonNode attachment = first(node.path("attachments"));
                attrs.put("mount_point", attachment == null ? UNKNOWN
                        : unknown(text(attachment, "device")));
            }
            case "rds" -> normalizeRds(node, id, attrs);
            case "elb" -> {
                attrs.put("lb_id", id);
                attrs.put("vip", unknown(text(node, "vip_address", "vip")));
                attrs.put("listeners", listeners(node));
            }
            case "sg" -> {
                attrs.put("sg_id", id);
                attrs.put("rules", rules(node));
            }
            default -> {
                return Optional.empty();
            }
        }
        return Optional.of(new RawResource(ciType, id, region, account,
                name == null ? id : name, attrs, tags(node), relations));
    }

    private void normalizeEcs(JsonNode node, String id, Map<String, Object> attrs,
                              List<RawRelation> relations) {
        attrs.put("instance_id", id);
        JsonNode flavor = node.path("flavor");
        attrs.put("spec", unknown(text(node, "flavor_id")
                == null ? text(flavor, "id") : text(node, "flavor_id")));
        JsonNode image = node.path("image");
        attrs.put("image", unknown(text(node, "image_id")
                == null ? text(image, "id") : text(node, "image_id")));
        attrs.put("status", ecsStatus(text(node, "status")));
        attrs.put("zone", unknown(text(node, "availability_zone",
                "OS-EXT-AZ:availability_zone")));

        List<String> fixed = new ArrayList<>();
        List<String> floating = new ArrayList<>();
        JsonNode addresses = node.path("addresses");
        Iterator<Map.Entry<String, JsonNode>> networks = addresses.fields();
        while (networks.hasNext()) {
            for (JsonNode address : networks.next().getValue()) {
                String addr = text(address, "addr");
                if (addr == null) {
                    continue;
                }
                if ("floating".equalsIgnoreCase(text(address, "OS-EXT-IPS:type"))) {
                    floating.add(addr);
                } else {
                    fixed.add(addr);
                }
            }
        }
        // IP attributes carry an IPv4 validator; an absent IP must be omitted,
        // not set to "unknown" (which would fail validation). spec/image/zone
        // have no validator, so they use the documented "unknown" sentinel.
        if (!fixed.isEmpty()) {
            attrs.put("private_ip", fixed.get(0));
        }
        if (!floating.isEmpty()) {
            attrs.put("public_ip", floating.get(0));
        }
    }

    private void normalizeRds(JsonNode node, String id, Map<String, Object> attrs) {
        attrs.put("instance_id", id);
        JsonNode datastore = node.path("datastore");
        String engine = text(datastore, "type");
        attrs.put("engine", engine == null ? "mysql" : engine.toLowerCase(Locale.ROOT));
        attrs.put("engine_version", unknown(text(datastore, "version")));
        attrs.put("spec", unknown(text(node, "flavor_ref")));
        JsonNode ips = node.path("private_ips");
        String endpoint = ips.isArray() && !ips.isEmpty()
                ? text(ips.get(0), "addr") : text(node, "private_ip", "endpoint");
        attrs.put("endpoint", unknown(endpoint));
        attrs.put("port", node.path("port").asInt(3306));
    }

    private static List<Object> listeners(JsonNode node) {
        List<Object> listeners = new ArrayList<>();
        for (JsonNode listener : node.path("listeners")) {
            if (listener.isObject()) {
                Map<String, Object> item = new LinkedHashMap<>();
                item.put("protocol", text(listener, "protocol"));
                item.put("port", listener.path("protocol_port").asInt());
                listeners.add(item);
            } else if (listener.isTextual()) {
                listeners.add(listener.asText());
            }
        }
        return listeners;
    }

    private static List<Object> rules(JsonNode node) {
        List<Object> rules = new ArrayList<>();
        for (JsonNode rule : node.path("security_group_rules")) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("direction", text(rule, "direction"));
            item.put("protocol", text(rule, "protocol"));
            item.put("portRange", text(rule, "port_range_min") + "-"
                    + text(rule, "port_range_max"));
            item.put("remoteIp", text(rule, "remote_ip_prefix"));
            rules.add(item);
        }
        return rules;
    }

    private static Map<String, String> tags(JsonNode node) {
        Map<String, String> tags = new LinkedHashMap<>();
        for (JsonNode tag : node.path("tags")) {
            String key = text(tag, "key");
            if (key != null) {
                tags.put(key, text(tag, "value") == null ? "" : text(tag, "value"));
            }
        }
        return tags;
    }

    private static String ecsStatus(String huaweiStatus) {
        if (huaweiStatus == null) {
            return "error";
        }
        return switch (huaweiStatus.toUpperCase(Locale.ROOT)) {
            case "ACTIVE", "RUNNING" -> "running";
            case "SHUTOFF", "STOPPED" -> "stopped";
            default -> "error";
        };
    }

    private static JsonNode first(JsonNode array) {
        return array.isArray() && !array.isEmpty() ? array.get(0) : null;
    }

    private static String text(JsonNode node, String... fields) {
        if (node == null || node.isMissingNode() || node.isNull()) {
            return null;
        }
        for (String field : fields) {
            JsonNode value = node.get(field);
            if (value != null && !value.isNull() && !value.isMissingNode()
                    && !value.asText().isBlank()) {
                return value.asText();
            }
        }
        return null;
    }

    private static String unknown(String value) {
        return value == null ? UNKNOWN : value;
    }
}