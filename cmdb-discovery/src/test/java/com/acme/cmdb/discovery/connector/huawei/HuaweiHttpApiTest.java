package com.acme.cmdb.discovery.connector.huawei;

import com.acme.cmdb.discovery.app.DiscoveryProperties;
import com.acme.cmdb.discovery.spi.CollectContext;
import com.fasterxml.jackson.databind.JsonNode;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** Real adapter contract against a local Huawei-shaped HTTP stub. */
class HuaweiHttpApiTest {

    private HttpServer server;
    private String base;
    private final AtomicInteger calls = new AtomicInteger();
    private final List<String> authorizations = new ArrayList<>();
    private final List<String> methods = new ArrayList<>();
    private final List<String> paths = new ArrayList<>();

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
    void aggregates_marker_pages_for_ecs_and_signs_each_request() {
        HuaweiHttpApi api = api();

        List<com.fasterxml.jackson.databind.JsonNode> servers = api.list("ecs", context());

        assertThat(servers).extracting(node -> node.path("id").asText())
                .containsExactly("srv-1", "srv-2", "srv-3");
        assertThat(calls.get()).isGreaterThanOrEqualTo(2);
        assertThat(authorizations).isNotEmpty().allSatisfy(header -> {
            assertThat(header).startsWith("SDK-HMAC-SHA256 Access=AK-TEST");
            assertThat(header).contains("SignedHeaders=host;x-sdk-date")
                    .contains("Signature=");
        });
    }

    @Test
    void aggregates_offset_pages_for_rds() {
        List<com.fasterxml.jackson.databind.JsonNode> instances = api().list("rds", context());

        assertThat(instances).extracting(node -> node.path("id").asText())
                .containsExactly("rds-1", "rds-2", "rds-3");
    }

    @Test
    void covers_every_m1_service_endpoint() {
        HuaweiHttpApi api = api();
        for (String type : List.of("vpc", "subnet", "eip", "evs", "elb", "sg")) {
            assertThat(api.list(type, context())).as(type).hasSize(1);
        }
    }

    @Test
    void resolves_eip_port_binding_to_the_bound_instance() {
        JsonNode eip = api().list("eip", context()).get(0);

        assertThat(eip.path("id").asText()).isEqualTo("eip-1");
        assertThat(eip.path("instance_id").asText()).isEqualTo("srv-1");
        assertThat(paths).contains("/v1/project-1/ports/port-1");
    }

    @Test
    void missing_project_id_is_a_clear_failure() {
        CollectContext ctx = new CollectContext(1, 1, "huawei", "acct", "cn-north-4", "ecs",
                "full", null, Map.of(), cursor -> {
        }, Map.of("access_key", "AK-TEST", "secret_key", "SK-TEST"));

        assertThatThrownBy(() -> api().list("ecs", ctx))
                .isInstanceOf(HuaweiApiException.class)
                .hasMessageContaining("project_id");
    }

    @Test
    void non_2xx_raises_without_leaking_credentials() {
        CollectContext ctx = new CollectContext(1, 1, "huawei", "acct", "cn-north-4", "vpc",
                "full", null, Map.of(), cursor -> {
        }, Map.of("access_key", "AK-TEST", "secret_key", "SK-TEST",
                "project_id", "bad-project"));

        assertThatThrownBy(() -> api().list("vpc", ctx))
                .isInstanceOf(HuaweiApiException.class)
                .satisfies(error -> assertThat(((HuaweiApiException) error).status())
                        .isEqualTo(401))
                .hasMessageNotContaining("SK-TEST")
                .hasMessageNotContaining("AK-TEST");
    }

    /**
     * Locks the read-only contract: collecting every M1 resource type must only
     * produce signed GETs against Huawei list/detail endpoints. A future change
     * that adds a create/update/delete/action call fails here.
     */
    @Test
    void every_request_is_a_get_against_a_read_only_list_endpoint() {
        HuaweiHttpApi api = api();
        for (String type : HuaweiConnector.RESOURCE_TYPES) {
            api.list(type, context());
        }

        Set<String> readOnlyEndpoints = Set.of(
                "/v1/project-1/cloudservers/detail",
                "/v1/project-1/vpcs",
                "/v1/project-1/subnets",
                "/v1/project-1/publicips",
                "/v2/project-1/cloudvolumes/detail",
                "/v3/project-1/instances",
                "/v2/project-1/elbs",
                "/v1/project-1/security-groups");
        assertThat(methods).isNotEmpty().containsOnly("GET");
        // The EIP port lookup is an extra read-only sub-resource; every other
        // path must be one of the eight list/detail endpoints.
        assertThat(paths).allSatisfy(path -> assertThat(
                readOnlyEndpoints.contains(path) || path.startsWith("/v1/project-1/ports/"))
                .as("read-only path %s", path).isTrue());
        assertThat(new LinkedHashSet<>(paths)).containsAll(readOnlyEndpoints);
    }

    @Test
    void url_shaping_credentials_are_rejected_before_any_request() {
        assertThatThrownBy(() -> api().list("ecs", contextWith("../../v1/evil", "cn-north-4")))
                .isInstanceOf(HuaweiApiException.class)
                .hasMessageContaining("project_id");
        assertThatThrownBy(() -> api().list("ecs",
                contextWith("project-1", "cn-north-4.evil.com/x")))
                .isInstanceOf(HuaweiApiException.class)
                .hasMessageContaining("region");
        assertThat(calls.get()).isZero();
    }

    // ------------------------------------------------------------------

    private HuaweiHttpApi api() {
        DiscoveryProperties properties = new DiscoveryProperties();
        properties.setApiPageSize(2);
        properties.setApiMaxPages(10);
        properties.setApiRetries(0);
        properties.setLiveProbeTimeoutSeconds(3);
        return new HuaweiHttpApi(properties, (service, region) -> base,
                HttpClient.newHttpClient());
    }

    private CollectContext context() {
        return contextWith("project-1", "cn-north-4");
    }

    private CollectContext contextWith(String projectId, String region) {
        return new CollectContext(1, 1, "huawei", "acct", region, "all", "full", null,
                Map.of(), cursor -> {
        }, Map.of("access_key", "AK-TEST", "secret_key", "SK-TEST",
                "project_id", projectId));
    }

    private void handle(HttpExchange exchange) throws IOException {
        calls.incrementAndGet();
        methods.add(exchange.getRequestMethod());
        String path = exchange.getRequestURI().getPath();
        paths.add(path);
        String authorization = exchange.getRequestHeaders().getFirst("Authorization");
        authorizations.add(authorization == null ? "" : authorization);
        String query = exchange.getRequestURI().getRawQuery();
        String body;
        if (path.startsWith("/v1/bad-project/")) {
            exchange.sendResponseHeaders(401, -1);
            exchange.close();
            return;
        }
        if (path.contains("cloudservers")) {
            if (query != null && query.contains("marker=srv-2")) {
                body = "{\"servers\":[{\"id\":\"srv-3\",\"name\":\"srv-3\"}]}";
            } else {
                body = "{\"servers\":[{\"id\":\"srv-1\",\"name\":\"srv-1\"},"
                        + "{\"id\":\"srv-2\",\"name\":\"srv-2\"}]}";
            }
        } else if (path.contains("/v3/") && path.endsWith("/instances")) {
            body = query != null && query.contains("offset=2")
                    ? "{\"instances\":[{\"id\":\"rds-3\"}]}"
                    : "{\"instances\":[{\"id\":\"rds-1\"},{\"id\":\"rds-2\"}]}";
        } else if (path.contains("/vpcs")) {
            body = "{\"vpcs\":[{\"id\":\"vpc-1\",\"name\":\"vpc-1\"}]}";
        } else if (path.contains("/subnets")) {
            body = "{\"subnets\":[{\"id\":\"subnet-1\"}]}";
        } else if (path.contains("/publicips")) {
            body = "{\"publicips\":[{\"id\":\"eip-1\","
                    + "\"publicip_address\":\"49.0.0.10\",\"port_id\":\"port-1\"}]}";
        } else if (path.endsWith("/ports/port-1")) {
            body = "{\"port\":{\"id\":\"port-1\",\"device_id\":\"srv-1\","
                    + "\"device_owner\":\"compute:nova\"}}";
        } else if (path.contains("/cloudvolumes")) {
            body = "{\"volumes\":[{\"id\":\"vol-1\"}]}";
        } else if (path.contains("/elbs")) {
            body = "{\"loadbalancers\":[{\"id\":\"lb-1\"}]}";
        } else if (path.contains("/security-groups")) {
            body = "{\"security_groups\":[{\"id\":\"sg-1\"}]}";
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
}