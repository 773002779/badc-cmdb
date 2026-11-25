package com.acme.cmdb.discovery.connector.k8s;

import com.acme.cmdb.discovery.app.DiscoveryProperties;
import com.acme.cmdb.discovery.spi.CollectContext;
import com.acme.cmdb.discovery.spi.RawResource;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** Real Kubernetes adapter contract against a local API-server stub. */
class K8sHttpApiTest {

    private HttpServer server;
    private String base;
    private final AtomicInteger podCalls = new AtomicInteger();
    private String lastAuthorization;

    @BeforeEach
    void start() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", this::handle);
        server.start();
        base = "http://127.0.0.1:" + server.getAddress().getPort();
    }

    @AfterEach
    void stop() {
        if (server != null) {
            server.stop(0);
        }
    }

    @Test
    void assembles_a_real_snapshot_with_continue_pagination() {
        K8sHttpApi api = api();

        JsonNode snapshot = api.snapshot(context("good-token"));

        assertThat(snapshot.path("cluster").path("version").asText()).isEqualTo("v1.29.3");
        assertThat(snapshot.path("nodes").size()).isEqualTo(1);
        assertThat(snapshot.path("namespaces").size()).isEqualTo(1);
        assertThat(snapshot.path("workloads").size()).isEqualTo(1);
        assertThat(snapshot.path("pods").size()).isEqualTo(3);
        assertThat(snapshot.path("services").size()).isEqualTo(1);
        assertThat(snapshot.path("ingresses").size()).isEqualTo(1);
        assertThat(snapshot.path("pvcs").size()).isEqualTo(1);
        assertThat(podCalls.get()).isEqualTo(2);
        assertThat(lastAuthorization).isEqualTo("Bearer good-token");
    }

    @Test
    void snapshot_feeds_the_existing_normalizer() {
        JsonNode snapshot = api().snapshot(context("good-token"));

        List<RawResource> resources = new K8sNormalizer().normalize(snapshot,
                context("good-token"));

        assertThat(resources).extracting(RawResource::resourceType)
                .contains("k8s_cluster", "k8s_node", "k8s_workload", "k8s_pod",
                        "k8s_service", "k8s_ingress", "k8s_pvc");
        // The terminated pod outside the retention window is sampled away.
        assertThat(resources).filteredOn(resource -> resource.resourceType().equals("k8s_pod"))
                .hasSize(2);
        RawResource pod = resources.stream()
                .filter(resource -> resource.resourceId().equals("pod-uid-1"))
                .findFirst().orElseThrow();
        assertThat(pod.attrs()).containsEntry("ip", "10.20.1.11")
                .containsEntry("phase", "Running");
        assertThat(pod.relations()).isNotEmpty();
        RawResource workload = resources.stream()
                .filter(resource -> resource.resourceType().equals("k8s_workload"))
                .findFirst().orElseThrow();
        assertThat(workload.relations())
                .anyMatch(relation -> relation.typeCode().equals("DEPLOYS"));
    }

    @Test
    void unauthorized_token_raises_a_clear_failure() {
        assertThatThrownBy(() -> api().snapshot(context("bad-token")))
                .isInstanceOf(K8sApiException.class)
                .satisfies(error -> assertThat(((K8sApiException) error).status()).isEqualTo(401))
                .hasMessageContaining("HTTP 401");
    }

    @Test
    void missing_api_server_is_a_clear_failure() {
        CollectContext ctx = new CollectContext(1, 1, "k8s", "cluster", "cluster", "all",
                "full", null, Map.of(), cursor -> {
        }, Map.of("token", "good-token"));

        assertThatThrownBy(() -> api().snapshot(ctx))
                .isInstanceOf(K8sApiException.class)
                .hasMessageContaining("api_server");
    }

    // ------------------------------------------------------------------

    private K8sHttpApi api() {
        DiscoveryProperties properties = new DiscoveryProperties();
        properties.setApiPageSize(2);
        properties.setApiMaxPages(10);
        properties.setApiRetries(0);
        properties.setLiveProbeTimeoutSeconds(3);
        return new K8sHttpApi(properties);
    }

    private CollectContext context(String token) {
        return new CollectContext(1, 1, "k8s", "cluster-uid-1", "cluster-uid-1", "all",
                "full", null, Map.of(), cursor -> {
        }, Map.of("api_server", base, "token", token, "cluster_id", "cluster-uid-1",
                "cluster_name", "prod-cluster"));
    }

    private void handle(HttpExchange exchange) throws IOException {
        String path = exchange.getRequestURI().getPath();
        String query = exchange.getRequestURI().getRawQuery();
        String authorization = exchange.getRequestHeaders().getFirst("Authorization");
        lastAuthorization = authorization;
        if (!"Bearer good-token".equals(authorization)) {
            exchange.sendResponseHeaders(401, -1);
            exchange.close();
            return;
        }
        String body;
        if (path.equals("/version")) {
            body = "{\"gitVersion\":\"v1.29.3\"}";
        } else if (path.equals("/api/v1/nodes")) {
            body = items("[{\"metadata\":{\"name\":\"node-1\",\"uid\":\"node-uid-1\"},"
                    + "\"status\":{\"addresses\":[{\"type\":\"InternalIP\",\"address\":\"10.20.0.11\"}],"
                    + "\"conditions\":[{\"type\":\"Ready\",\"status\":\"True\"}],"
                    + "\"capacity\":{\"cpu\":\"16\",\"memory\":\"64Gi\"}}}]");
        } else if (path.equals("/api/v1/namespaces")) {
            body = items("[{\"metadata\":{\"name\":\"aaa\"}}]");
        } else if (path.equals("/apis/apps/v1/deployments")) {
            body = items("[{\"metadata\":{\"name\":\"order-api\",\"namespace\":\"aaa\","
                    + "\"uid\":\"wl-uid-1\",\"labels\":{\"app\":\"order-api\"}},"
                    + "\"spec\":{\"replicas\":2,\"template\":{\"spec\":{\"containers\":"
                    + "[{\"image\":\"registry/order-api:1.2.3\"}]}}}}]");
        } else if (path.equals("/apis/apps/v1/replicasets")) {
            body = items("[{\"metadata\":{\"name\":\"order-api-7d9f\",\"namespace\":\"aaa\","
                    + "\"uid\":\"rs-uid-1\",\"ownerReferences\":[{\"kind\":\"Deployment\","
                    + "\"name\":\"order-api\",\"uid\":\"wl-uid-1\"}]}}]");
        } else if (path.startsWith("/apis/apps/") || path.startsWith("/apis/batch/")) {
            body = items("[]");
        } else if (path.equals("/api/v1/pods")) {
            podCalls.incrementAndGet();
            if (query != null && query.contains("continue=")) {
                body = "{\"items\":[{\"metadata\":{\"name\":\"payment-1\","
                        + "\"namespace\":\"aaa\",\"uid\":\"pod-uid-2\","
                        + "\"ownerReferences\":[{\"kind\":\"ReplicaSet\",\"name\":\"order-api-7d9f\","
                        + "\"uid\":\"rs-uid-1\"}]},"
                        + "\"spec\":{\"nodeName\":\"node-1\"},"
                        + "\"status\":{\"phase\":\"Running\",\"podIP\":\"10.20.1.12\"}}],"
                        + "\"metadata\":{\"continue\":\"\"}}";
            } else {
                body = "{\"items\":[{\"metadata\":{\"name\":\"order-api-7d9f\","
                        + "\"namespace\":\"aaa\",\"uid\":\"pod-uid-1\","
                        + "\"ownerReferences\":[{\"kind\":\"ReplicaSet\",\"name\":\"order-api-7d9f\","
                        + "\"uid\":\"rs-uid-1\"}]},"
                        + "\"spec\":{\"nodeName\":\"node-1\",\"volumes\":[{\"name\":\"data\","
                        + "\"persistentVolumeClaim\":{\"claimName\":\"order-data\"}}]},"
                        + "\"status\":{\"phase\":\"Running\",\"podIP\":\"10.20.1.11\"}},"
                        + "{\"metadata\":{\"name\":\"order-api-old\",\"namespace\":\"aaa\","
                        + "\"uid\":\"pod-uid-old\"},\"spec\":{},\"status\":{\"phase\":\"Succeeded\","
                        + "\"completionTime\":\"2020-01-01T00:00:00Z\"}}],"
                        + "\"metadata\":{\"continue\":\"next-page\"}}";
            }
        } else if (path.equals("/api/v1/services")) {
            body = items("[{\"metadata\":{\"name\":\"order-svc\",\"namespace\":\"aaa\","
                    + "\"uid\":\"svc-uid-1\"},\"spec\":{\"type\":\"ClusterIP\","
                    + "\"clusterIP\":\"10.20.2.10\",\"selector\":{\"app\":\"order-api\"},"
                    + "\"ports\":[{\"port\":80,\"targetPort\":8080}]}}]");
        } else if (path.equals("/apis/networking.k8s.io/v1/ingresses")) {
            body = items("[{\"metadata\":{\"name\":\"order-ing\",\"namespace\":\"aaa\","
                    + "\"uid\":\"ing-uid-1\"},\"spec\":{\"rules\":[{\"host\":\"order.example.com\","
                    + "\"http\":{\"paths\":[{\"backend\":{\"service\":{\"name\":\"order-svc\"}}}]}}]}}]");
        } else if (path.equals("/api/v1/persistentvolumeclaims")) {
            body = items("[{\"metadata\":{\"name\":\"order-data\",\"namespace\":\"aaa\","
                    + "\"uid\":\"pvc-uid-1\"},\"spec\":{\"storageClassName\":\"csi-disk\"},"
                    + "\"status\":{\"phase\":\"Bound\",\"capacity\":{\"storage\":\"100Gi\"}}}]");
        } else {
            exchange.sendResponseHeaders(404, -1);
            exchange.close();
            return;
        }
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().add("Content-Type", "application/json");
        exchange.sendResponseHeaders(200, bytes.length);
        exchange.getResponseBody().write(bytes);
        exchange.close();
    }

    private static String items(String array) {
        return "{\"items\":" + array + ",\"metadata\":{}}";
    }
}