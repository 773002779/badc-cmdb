package com.acme.cmdb.discovery.connector.k8s;

import com.acme.cmdb.discovery.spi.CollectContext;
import com.acme.cmdb.discovery.spi.RawRelation;
import com.acme.cmdb.discovery.spi.RawResource;
import com.fasterxml.jackson.databind.JsonNode;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Normalizes one Kubernetes snapshot into cluster/node/workload/pod/service/
 * ingress/PVC CIs and ownerRef/selector relations.
 *
 * <p>Pods are sampled: a terminated pod (Succeeded/Failed) whose completion time
 * is older than {@code pod_retention_days} (default 7) is dropped before it ever
 * reaches the write path (FR-CLD-01). Namespace becomes the {@code system} tag,
 * so the org mapping does not need a dedicated namespace table in M1.</p>
 */
public class K8sNormalizer {

    private static final int DEFAULT_POD_RETENTION_DAYS = 7;
    private static final List<String> WORKLOAD_KINDS = List.of(
            "Deployment", "StatefulSet", "DaemonSet", "Job", "CronJob");

    public List<RawResource> normalize(JsonNode snapshot, CollectContext ctx) {
        JsonNode clusterNode = snapshot.path("cluster");
        String clusterId = firstText(clusterNode, "id", "uid", "name");
        if (clusterId == null) {
            clusterId = "cluster";
        }
        String clusterName = firstText(clusterNode, "name");
        String region = ctx.region();
        String account = ctx.account();

        List<RawResource> resources = new ArrayList<>();
        Map<String, List<RawRelation>> relations = new LinkedHashMap<>();

        Map<String, Object> clusterAttrs = new LinkedHashMap<>();
        clusterAttrs.put("cluster_id", clusterId);
        clusterAttrs.put("version", unknown(firstText(clusterNode, "version")));
        clusterAttrs.put("network_mode", networkMode(firstText(clusterNode, "network_mode")));
        clusterAttrs.put("node_count", snapshot.path("nodes").size());
        resources.add(new RawResource("k8s_cluster", clusterId, region, account,
                clusterName == null ? clusterId : clusterName, clusterAttrs,
                Map.of("system", clusterName == null ? clusterId : clusterName), List.of()));

        Map<String, String> nodeIds = new LinkedHashMap<>();
        for (JsonNode node : snapshot.path("nodes")) {
            String nodeId = metadataId(node);
            if (nodeId == null) {
                continue;
            }
            String nodeName = metadataName(node);
            nodeIds.put(nodeName == null ? nodeId : nodeName, nodeId);
            Map<String, Object> attrs = new LinkedHashMap<>();
            attrs.put("node_name", nodeName == null ? nodeId : nodeName);
            attrs.put("ip", unknown(internalIp(node)));
            attrs.put("spec", unknown(nodeSpec(node)));
            attrs.put("status", nodeStatus(node));
            resources.add(new RawResource("k8s_node", nodeId, region, account,
                    nodeName == null ? nodeId : nodeName, attrs, Map.of(), List.of()));
            relations.computeIfAbsent(clusterId, ignored -> new ArrayList<>())
                    .add(RawRelation.of("CONTAINS", "k8s_cluster", clusterId,
                            "k8s_node", nodeId));
        }

        Map<String, Workload> workloads = new LinkedHashMap<>();
        for (JsonNode workload : snapshot.path("workloads")) {
            String id = metadataId(workload);
            if (id == null) {
                continue;
            }
            String namespace = metadataNamespace(workload);
            String name = metadataName(workload);
            String kind = workload.path("kind").asText("Deployment");
            workloads.put(namespace + "/" + name, new Workload(id, namespace, name, kind,
                    labels(workload)));
            Map<String, Object> attrs = new LinkedHashMap<>();
            attrs.put("namespace", unknown(namespace));
            attrs.put("kind", WORKLOAD_KINDS.contains(kind) ? kind : "Deployment");
            attrs.put("replicas", workload.path("spec").path("replicas").asInt(0));
            attrs.put("image", unknown(firstImage(workload)));
            resources.add(new RawResource("k8s_workload", id, region, account,
                    name == null ? id : name, attrs, namespaceTags(namespace), List.of()));
        }

        Map<String, String> pvcIds = new LinkedHashMap<>();
        List<JsonNode> pvcNodes = new ArrayList<>();
        for (JsonNode pvc : snapshot.path("pvcs")) {
            String id = metadataId(pvc);
            if (id == null) {
                continue;
            }
            String namespace = metadataNamespace(pvc);
            String name = metadataName(pvc);
            pvcIds.put(namespace + "/" + name, id);
            pvcNodes.add(pvc);
            Map<String, Object> attrs = new LinkedHashMap<>();
            attrs.put("namespace", unknown(namespace));
            attrs.put("pvc_name", name == null ? id : name);
            attrs.put("storage_class", unknown(pvc.path("spec").path("storageClassName").asText(null)));
            attrs.put("capacity_gb", capacityGb(pvc.path("status").path("capacity").path("storage")
                    .asText(null)));
            attrs.put("phase", pvcPhase(pvc.path("status").path("phase").asText(null)));
            resources.add(new RawResource("k8s_pvc", id, region, account,
                    name == null ? id : name, attrs, namespaceTags(namespace), List.of()));
        }

        int retentionDays = intConfig(ctx.config(), "pod_retention_days",
                DEFAULT_POD_RETENTION_DAYS);
        Instant cutoff = Instant.now().minus(Duration.ofDays(retentionDays));
        for (JsonNode pod : snapshot.path("pods")) {
            String id = metadataId(pod);
            if (id == null || expired(pod, cutoff)) {
                continue;
            }
            String namespace = metadataNamespace(pod);
            String name = metadataName(pod);
            String phase = podPhase(pod.path("status").path("phase").asText(null));
            String ownerKind = ownerKind(pod);
            String ownerName = ownerName(pod);
            String workloadKey = namespace + "/" + workloadName(ownerKind, ownerName);
            Workload workload = workloads.get(workloadKey);
            String workloadId = workload == null ? null : workload.id();

            Map<String, Object> attrs = new LinkedHashMap<>();
            attrs.put("pod_uid", id);
            attrs.put("ip", unknown(firstText(pod.path("status"), "podIP")));
            attrs.put("phase", phase);
            attrs.put("node_name", unknown(firstText(pod.path("spec"), "nodeName")));
            attrs.put("namespace", unknown(namespace));
            attrs.put("kind", WORKLOAD_KINDS.contains(ownerKind) ? ownerKind : "Deployment");

            List<RawRelation> podRelations = new ArrayList<>();
            String nodeName = firstText(pod.path("spec"), "nodeName");
            String nodeId = nodeName == null ? null : nodeIds.get(nodeName);
            if (nodeId != null) {
                podRelations.add(RawRelation.of("RUNS_ON", "k8s_pod", id, "k8s_node", nodeId));
            }
            for (JsonNode volume : pod.path("spec").path("volumes")) {
                String claim = firstText(volume.path("persistentVolumeClaim"), "claimName");
                String pvcId = claim == null ? null : pvcIds.get(namespace + "/" + claim);
                if (pvcId != null) {
                    podRelations.add(RawRelation.of("MOUNTS", "k8s_pod", id, "k8s_pvc", pvcId));
                }
            }
            if (workloadId != null) {
                relations.computeIfAbsent(workloadId, ignored -> new ArrayList<>())
                        .add(RawRelation.of("DEPLOYS", "k8s_workload", workloadId,
                                "k8s_pod", id));
            }
            relations.put(id, podRelations);
            resources.add(new RawResource("k8s_pod", id, region, account,
                    name == null ? id : name, attrs, namespaceTags(namespace), List.of()));
        }

        Map<String, String> serviceIds = new LinkedHashMap<>();
        for (JsonNode service : snapshot.path("services")) {
            String id = metadataId(service);
            if (id == null) {
                continue;
            }
            String namespace = metadataNamespace(service);
            String name = metadataName(service);
            serviceIds.put(namespace + "/" + name, id);
            Map<String, Object> attrs = new LinkedHashMap<>();
            attrs.put("namespace", unknown(namespace));
            attrs.put("service_name", name == null ? id : name);
            attrs.put("service_type", serviceType(service.path("spec").path("type").asText(null)));
            attrs.put("cluster_ip", unknown(firstText(service.path("spec"), "clusterIP")));
            attrs.put("ports", ports(service));
            List<RawRelation> serviceRelations = new ArrayList<>();
            Map<String, String> selector = stringMap(service.path("spec").path("selector"));
            for (Workload workload : workloads.values()) {
                if (namespace.equals(workload.namespace())
                        && matches(selector, workload.labels())) {
                    serviceRelations.add(RawRelation.of("CONNECTS_TO", "k8s_service", id,
                            "k8s_workload", workload.id()));
                }
            }
            relations.put(id, serviceRelations);
            resources.add(new RawResource("k8s_service", id, region, account,
                    name == null ? id : name, attrs, namespaceTags(namespace), List.of()));
        }

        for (JsonNode ingress : snapshot.path("ingresses")) {
            String id = metadataId(ingress);
            if (id == null) {
                continue;
            }
            String namespace = metadataNamespace(ingress);
            String name = metadataName(ingress);
            List<String> hosts = new ArrayList<>();
            String backendService = null;
            for (JsonNode rule : ingress.path("spec").path("rules")) {
                String host = firstText(rule, "host");
                if (host != null) {
                    hosts.add(host);
                }
                String serviceName = firstText(rule.path("http").path("paths").path(0)
                        .path("backend").path("service"), "name");
                if (backendService == null) {
                    backendService = serviceName;
                }
            }
            Map<String, Object> attrs = new LinkedHashMap<>();
            attrs.put("namespace", unknown(namespace));
            attrs.put("ingress_name", name == null ? id : name);
            attrs.put("hosts", hosts);
            attrs.put("service_name", unknown(backendService));
            List<RawRelation> ingressRelations = new ArrayList<>();
            String serviceId = backendService == null ? null
                    : serviceIds.get(namespace + "/" + backendService);
            if (serviceId != null) {
                ingressRelations.add(RawRelation.of("CONNECTS_TO", "k8s_ingress", id,
                        "k8s_service", serviceId));
            }
            relations.put(id, ingressRelations);
            resources.add(new RawResource("k8s_ingress", id, region, account,
                    name == null ? id : name, attrs, namespaceTags(namespace), List.of()));
        }

        List<RawResource> withRelations = new ArrayList<>(resources.size());
        for (RawResource resource : resources) {
            withRelations.add(resource.withRelations(
                    relations.getOrDefault(resource.resourceId(), List.of())));
        }
        return withRelations;
    }

    // ------------------------------------------------------------------
    // Field helpers
    // ------------------------------------------------------------------

    private static boolean expired(JsonNode pod, Instant cutoff) {
        String phase = pod.path("status").path("phase").asText("");
        if (!"Succeeded".equalsIgnoreCase(phase) && !"Failed".equalsIgnoreCase(phase)) {
            return false;
        }
        String completion = firstText(pod.path("status"), "completionTime", "startTime");
        if (completion == null) {
            return false;
        }
        try {
            return Instant.parse(completion).isBefore(cutoff);
        } catch (RuntimeException e) {
            return false;
        }
    }

    private static String metadataId(JsonNode node) {
        String id = firstText(node.path("metadata"), "uid");
        if (id != null) {
            return id;
        }
        String namespace = metadataNamespace(node);
        String name = metadataName(node);
        return name == null ? null : (namespace == null ? name : namespace + "/" + name);
    }

    private static String metadataName(JsonNode node) {
        return firstText(node.path("metadata"), "name");
    }

    private static String metadataNamespace(JsonNode node) {
        String namespace = firstText(node.path("metadata"), "namespace");
        return namespace == null ? "default" : namespace;
    }

    private static String ownerKind(JsonNode pod) {
        JsonNode owner = pod.path("metadata").path("ownerReferences").path(0);
        return firstText(owner, "kind");
    }

    private static String ownerName(JsonNode pod) {
        JsonNode owner = pod.path("metadata").path("ownerReferences").path(0);
        return firstText(owner, "name");
    }

    /** Deployment pods are owned by a ReplicaSet named {@code <workload>-<hash>}. */
    private static String workloadName(String ownerKind, String ownerName) {
        if (ownerName == null) {
            return "";
        }
        if ("ReplicaSet".equals(ownerKind)) {
            int separator = ownerName.lastIndexOf('-');
            return separator > 0 ? ownerName.substring(0, separator) : ownerName;
        }
        return ownerName;
    }

    private static String internalIp(JsonNode node) {
        for (JsonNode address : node.path("status").path("addresses")) {
            if ("InternalIP".equals(firstText(address, "type"))) {
                return firstText(address, "address");
            }
        }
        return null;
    }

    private static String nodeSpec(JsonNode node) {
        String cpu = firstText(node.path("status").path("capacity"), "cpu");
        String memory = firstText(node.path("status").path("capacity"), "memory");
        if (cpu == null && memory == null) {
            return null;
        }
        return (cpu == null ? "?" : cpu) + "/" + (memory == null ? "?" : memory);
    }

    private static String nodeStatus(JsonNode node) {
        for (JsonNode condition : node.path("status").path("conditions")) {
            if ("Ready".equals(firstText(condition, "type"))) {
                return "True".equalsIgnoreCase(firstText(condition, "status"))
                        ? "ready" : "not_ready";
            }
        }
        return "unknown";
    }

    private static String firstImage(JsonNode workload) {
        JsonNode containers = workload.path("spec").path("template").path("spec")
                .path("containers");
        return containers.isArray() && !containers.isEmpty()
                ? firstText(containers.get(0), "image") : null;
    }

    private static String serviceType(String type) {
        if (type == null) {
            return "ClusterIP";
        }
        return List.of("ClusterIP", "NodePort", "LoadBalancer", "ExternalName").contains(type)
                ? type : "ClusterIP";
    }

    private static List<Object> ports(JsonNode service) {
        List<Object> ports = new ArrayList<>();
        for (JsonNode port : service.path("spec").path("ports")) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("port", port.path("port").asInt());
            item.put("targetPort", firstText(port, "targetPort"));
            item.put("protocol", firstText(port, "protocol"));
            ports.add(item);
        }
        return ports;
    }

    private static String pvcPhase(String phase) {
        if (phase == null) {
            return "Pending";
        }
        return List.of("Pending", "Bound", "Lost").contains(phase) ? phase : "Pending";
    }

    private static int capacityGb(String storage) {
        if (storage == null) {
            return 0;
        }
        String text = storage.trim().toLowerCase(Locale.ROOT);
        try {
            if (text.endsWith("gi")) {
                return (int) Double.parseDouble(text.substring(0, text.length() - 2));
            }
            if (text.endsWith("g")) {
                return (int) Double.parseDouble(text.substring(0, text.length() - 1));
            }
            return (int) (Double.parseDouble(text) / (1024d * 1024d * 1024d));
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    private static String networkMode(String mode) {
        if (mode == null) {
            return "overlay";
        }
        return List.of("overlay", "underlay", "vpc").contains(mode) ? mode : "overlay";
    }

    private static String podPhase(String phase) {
        if (phase == null) {
            return "Unknown";
        }
        return List.of("Pending", "Running", "Succeeded", "Failed", "Unknown").contains(phase)
                ? phase : "Unknown";
    }

    private static Map<String, String> labels(JsonNode workload) {
        Map<String, String> labels = stringMap(workload.path("metadata").path("labels"));
        if (labels.isEmpty()) {
            labels = stringMap(workload.path("spec").path("template").path("metadata")
                    .path("labels"));
        }
        return labels;
    }

    private static Map<String, String> stringMap(JsonNode node) {
        Map<String, String> map = new LinkedHashMap<>();
        if (node != null && node.isObject()) {
            Iterator<Map.Entry<String, JsonNode>> fields = node.fields();
            while (fields.hasNext()) {
                Map.Entry<String, JsonNode> entry = fields.next();
                map.put(entry.getKey(), entry.getValue().asText());
            }
        }
        return map;
    }

    private static boolean matches(Map<String, String> selector, Map<String, String> labels) {
        if (selector.isEmpty()) {
            return false;
        }
        for (Map.Entry<String, String> entry : selector.entrySet()) {
            if (!entry.getValue().equals(labels.get(entry.getKey()))) {
                return false;
            }
        }
        return true;
    }

    private static Map<String, String> namespaceTags(String namespace) {
        return Map.of("system", namespace == null ? "default" : namespace);
    }

    private static int intConfig(Map<String, Object> config, String key, int fallback) {
        Object value = config.get(key);
        return value instanceof Number number ? number.intValue() : fallback;
    }

    private static String firstText(JsonNode node, String... fields) {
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
        return value == null ? "unknown" : value;
    }

    private record Workload(String id, String namespace, String name, String kind,
                            Map<String, String> labels) {
    }
}