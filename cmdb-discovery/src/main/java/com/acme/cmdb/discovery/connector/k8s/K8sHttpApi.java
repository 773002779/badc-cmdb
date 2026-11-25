package com.acme.cmdb.discovery.connector.k8s;

import com.acme.cmdb.discovery.app.DiscoveryProperties;
import com.acme.cmdb.discovery.spi.CollectContext;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLParameters;
import javax.net.ssl.TrustManager;
import javax.net.ssl.X509TrustManager;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.security.SecureRandom;
import java.security.cert.X509Certificate;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Real Kubernetes API snapshot adapter (no fabric8 dependency).
 *
 * <p>Lists nodes, namespaces, five workload kinds, pods, services, ingresses and
 * PVCs, then assembles the same snapshot document the fixture adapter returns,
 * so {@link K8sNormalizer} stays the single normalization point. List calls
 * follow the {@code metadata.continue} token, and every request uses the
 * ServiceAccount bearer token from the account credentials.</p>
 *
 * <p>{@code insecure_skip_tls_verify=true} installs a trust-all SSL context for
 * self-signed test clusters; it is opt-in per account and never the default.</p>
 */
public class K8sHttpApi implements K8sApi {

    private static final ObjectMapper JSON = new ObjectMapper();

    private record WorkloadKind(String kind, String path) {
    }

    private static final List<WorkloadKind> WORKLOAD_KINDS = List.of(
            new WorkloadKind("Deployment", "/apis/apps/v1/deployments"),
            new WorkloadKind("StatefulSet", "/apis/apps/v1/statefulsets"),
            new WorkloadKind("DaemonSet", "/apis/apps/v1/daemonsets"),
            new WorkloadKind("Job", "/apis/batch/v1/jobs"),
            new WorkloadKind("CronJob", "/apis/batch/v1/cronjobs"));

    private final DiscoveryProperties properties;

    public K8sHttpApi(DiscoveryProperties properties) {
        this.properties = properties;
    }

    @Override
    public JsonNode snapshot(CollectContext ctx) {
        String apiServer = required(ctx, "api_server").replaceAll("/+$", "");
        String token = required(ctx, "token");
        boolean insecure = "true".equalsIgnoreCase(ctx.credentials()
                .getOrDefault("insecure_skip_tls_verify", "false"));
        HttpClient http = client(insecure);
        ObjectNode snapshot = JSON.createObjectNode();

        String clusterId = blankToNull(ctx.credentials().get("cluster_id"));
        if (clusterId == null) {
            clusterId = blankToNull(ctx.account());
        }
        if (clusterId == null) {
            try {
                URI uri = URI.create(apiServer);
                clusterId = uri.getHost() + (uri.getPort() > 0 ? ":" + uri.getPort() : "");
            } catch (RuntimeException e) {
                clusterId = "cluster";
            }
        }
        String clusterName = blankToNull(ctx.credentials().get("cluster_name"));
        ObjectNode cluster = snapshot.putObject("cluster");
        cluster.put("id", clusterId);
        cluster.put("name", clusterName == null ? clusterId : clusterName);
        cluster.put("version", version(http, apiServer, token));

        snapshot.set("nodes", list(http, apiServer, token, "/api/v1/nodes"));
        snapshot.set("namespaces", names(http, apiServer, token));
        ArrayNode workloads = JSON.createArrayNode();
        for (WorkloadKind kind : WORKLOAD_KINDS) {
            for (JsonNode item : list(http, apiServer, token, kind.path())) {
                ObjectNode copy = item.deepCopy();
                copy.put("kind", kind.kind());
                workloads.add(copy);
            }
        }
        snapshot.set("workloads", workloads);
        snapshot.set("pods", pods(http, apiServer, token));
        snapshot.set("services", list(http, apiServer, token, "/api/v1/services"));
        snapshot.set("ingresses", list(http, apiServer, token,
                "/apis/networking.k8s.io/v1/ingresses"));
        snapshot.set("pvcs", list(http, apiServer, token,
                "/api/v1/persistentvolumeclaims"));
        return snapshot;
    }

    private String version(HttpClient http, String base, String token) {
        JsonNode body = get(http, base, token, "/version");
        String version = body.path("gitVersion").asText(null);
        return version == null ? "unknown" : version;
    }

    private ArrayNode names(HttpClient http, String base, String token) {
        ArrayNode names = JSON.createArrayNode();
        for (JsonNode item : list(http, base, token, "/api/v1/namespaces")) {
            String name = item.path("metadata").path("name").asText(null);
            if (name != null) {
                names.add(name);
            }
        }
        return names;
    }

    /**
     * Pods are owned by a ReplicaSet, not directly by a Deployment. Resolve the
     * ReplicaSet's owner so the normalizer can emit {@code DEPLOYS} edges to the
     * deployment the user actually sees.
     */
    private ArrayNode pods(HttpClient http, String base, String token) {
        Map<String, JsonNode> replicasetOwners = new java.util.HashMap<>();
        for (JsonNode rs : list(http, base, token, "/apis/apps/v1/replicasets")) {
            JsonNode owner = rs.path("metadata").path("ownerReferences").path(0);
            if ("Deployment".equals(owner.path("kind").asText(""))) {
                replicasetOwners.put(rs.path("metadata").path("uid").asText(""), owner);
            }
        }
        ArrayNode pods = JSON.createArrayNode();
        for (JsonNode pod : list(http, base, token, "/api/v1/pods")) {
            JsonNode firstOwner = pod.path("metadata").path("ownerReferences").path(0);
            JsonNode deployment = "ReplicaSet".equals(firstOwner.path("kind").asText(""))
                    ? replicasetOwners.get(firstOwner.path("uid").asText("")) : null;
            if (deployment == null) {
                pods.add(pod);
                continue;
            }
            ObjectNode copy = pod.deepCopy();
            ((ObjectNode) copy.path("metadata")).set("ownerReferences",
                    JSON.createArrayNode().add(deployment.deepCopy()));
            pods.add(copy);
        }
        return pods;
    }

    /** Follows {@code metadata.continue} until exhausted or the page cap is hit. */
    private ArrayNode list(HttpClient http, String base, String token, String path) {
        ArrayNode items = JSON.createArrayNode();
        String continuation = null;
        int pageSize = Math.max(1, Math.min(properties.getApiPageSize(), 1000));
        for (int page = 0; page < Math.max(1, properties.getApiMaxPages()); page++) {
            String query = "?limit=" + pageSize
                    + (continuation == null ? ""
                    : "&continue=" + java.net.URLEncoder.encode(continuation,
                            java.nio.charset.StandardCharsets.UTF_8));
            JsonNode body = get(http, base, token, path + query);
            JsonNode array = body.path("items");
            if (!array.isArray() || array.isEmpty()) {
                break;
            }
            array.forEach(items::add);
            String next = body.path("metadata").path("continue").asText("");
            if (next.isBlank() || next.equals(continuation)) {
                break;
            }
            continuation = next;
        }
        return items;
    }

    private JsonNode get(HttpClient http, String base, String token, String path) {
        URI uri = URI.create(base + path);
        HttpRequest request = HttpRequest.newBuilder(uri)
                .timeout(Duration.ofSeconds(Math.max(1, properties.getLiveProbeTimeoutSeconds())))
                .header("Authorization", "Bearer " + token)
                .header("Accept", "application/json")
                .GET()
                .build();
        RuntimeException last = null;
        for (int attempt = 0; attempt <= Math.max(0, properties.getApiRetries()); attempt++) {
            try {
                HttpResponse<String> response = http.send(request,
                        HttpResponse.BodyHandlers.ofString());
                int status = response.statusCode();
                if (status / 100 == 2) {
                    try {
                        return JSON.readTree(response.body());
                    } catch (Exception e) {
                        throw new K8sApiException("Kubernetes returned invalid JSON", e);
                    }
                }
                String message = "Kubernetes " + path + " returned HTTP " + status;
                if (status == 429 || status >= 500) {
                    last = new K8sApiException(message, status);
                    sleep(200L * (attempt + 1));
                    continue;
                }
                throw new K8sApiException(message, status);
            } catch (K8sApiException e) {
                throw e;
            } catch (Exception e) {
                last = new K8sApiException("Kubernetes request failed: "
                        + e.getClass().getSimpleName(), e);
                sleep(200L * (attempt + 1));
            }
        }
        throw last == null ? new K8sApiException("Kubernetes request failed", -1) : last;
    }

    private HttpClient client(boolean insecure) {
        HttpClient.Builder builder = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(Math.max(1,
                        properties.getLiveProbeTimeoutSeconds())));
        if (!insecure) {
            return builder.build();
        }
        try {
            TrustManager[] trustAll = {new X509TrustManager() {
                @Override
                public void checkClientTrusted(X509Certificate[] chain, String authType) {
                }

                @Override
                public void checkServerTrusted(X509Certificate[] chain, String authType) {
                }

                @Override
                public X509Certificate[] getAcceptedIssuers() {
                    return new X509Certificate[0];
                }
            }};
            SSLContext context = SSLContext.getInstance("TLS");
            context.init(null, trustAll, new SecureRandom());
            SSLParameters parameters = new SSLParameters();
            parameters.setEndpointIdentificationAlgorithm(null);
            return builder.sslContext(context).sslParameters(parameters).build();
        } catch (Exception e) {
            throw new K8sApiException("Cannot initialise insecure TLS", e);
        }
    }

    private static String required(CollectContext ctx, String field) {
        String value = ctx.credentials().get(field);
        if (value == null || value.isBlank()) {
            throw new K8sApiException("Kubernetes credential " + field + " is missing", -1);
        }
        return value;
    }

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value;
    }

    private static void sleep(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}