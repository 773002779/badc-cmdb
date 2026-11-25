package com.acme.cmdb.discovery.connector.huawei;

import com.acme.cmdb.discovery.app.DiscoveryProperties;
import com.acme.cmdb.discovery.spi.CollectContext;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Real Huawei Cloud REST adapter (AK/SK signed, no vendor SDK).
 *
 * <p>M1 lists eight services. Marker pagination is used by ECS/VPC/EIP/EVS/ELB
 * and security groups; RDS uses offset pagination. Endpoints are resolved per
 * region so the same adapter works in every Huawei region. The constructor
 * accepts a resolver and HTTP client so tests can point it at a local stub.</p>
 *
 * <p>The run is a full snapshot: the persisted collection cursor is not used to
 * resume a list call, because a half-consumed page could otherwise hide
 * resources from missing detection. Incremental cursors are an M2 concern.</p>
 *
 * <p><strong>Read-only by construction.</strong> Every request is a signed
 * {@code GET} against a list/detail endpoint (see {@link #SPECS}); this adapter
 * never calls create/update/delete/action APIs, and {@link HuaweiSigner} only
 * signs {@code GET}.</p>
 */
public class HuaweiHttpApi implements HuaweiApi {

    private static final Logger log = LoggerFactory.getLogger(HuaweiHttpApi.class);
    private static final ObjectMapper JSON = new ObjectMapper();

    private enum Pagination { MARKER, OFFSET }

    private record ServiceSpec(String service, String pathTemplate, String arrayField,
                               Pagination pagination) {
    }

    private static final Map<String, ServiceSpec> SPECS = Map.of(
            "ecs", new ServiceSpec("ecs", "/v1/%s/cloudservers/detail", "servers",
                    Pagination.MARKER),
            "vpc", new ServiceSpec("vpc", "/v1/%s/vpcs", "vpcs", Pagination.MARKER),
            "subnet", new ServiceSpec("vpc", "/v1/%s/subnets", "subnets", Pagination.MARKER),
            "eip", new ServiceSpec("vpc", "/v1/%s/publicips", "publicips", Pagination.MARKER),
            "evs", new ServiceSpec("evs", "/v2/%s/cloudvolumes/detail", "volumes",
                    Pagination.MARKER),
            "rds", new ServiceSpec("rds", "/v3/%s/instances", "instances", Pagination.OFFSET),
            "elb", new ServiceSpec("elb", "/v2/%s/elbs", "loadbalancers", Pagination.MARKER),
            "sg", new ServiceSpec("vpc", "/v1/%s/security-groups", "security_groups",
                    Pagination.MARKER));

    private final DiscoveryProperties properties;
    private final HuaweiEndpointResolver endpoints;
    private final HttpClient http;

    public HuaweiHttpApi(DiscoveryProperties properties) {
        this(properties, HuaweiEndpointResolver.huaweiCloud(),
                HttpClient.newBuilder()
                        .connectTimeout(Duration.ofSeconds(Math.max(1,
                                properties.getLiveProbeTimeoutSeconds())))
                        .build());
    }

    HuaweiHttpApi(DiscoveryProperties properties, HuaweiEndpointResolver endpoints,
                  HttpClient http) {
        this.properties = properties;
        this.endpoints = endpoints;
        this.http = http;
    }

    @Override
    public List<JsonNode> list(String resourceType, CollectContext ctx) {
        ServiceSpec spec = SPECS.get(resourceType == null
                ? "" : resourceType.toLowerCase(Locale.ROOT));
        if (spec == null) {
            throw new HuaweiApiException("Unsupported Huawei resource type: " + resourceType, -1);
        }
        String accessKey = required(ctx, "access_key");
        String secretKey = required(ctx, "secret_key");
        String projectId = required(ctx, "project_id");
        String region = ctx.region();
        if (region == null || region.isBlank()) {
            throw new HuaweiApiException("Huawei region is required", -1);
        }
        // Both values are interpolated into the URL path/host, so only URL-safe
        // characters are accepted; this cannot create a mutating request, but it
        // stops a malformed value from rewriting the target path or host.
        requireUrlSafe(projectId, "project_id");
        requireUrlSafe(region, "region");
        String base = endpoints.baseUrl(spec.service(), region);
        List<JsonNode> resources = spec.pagination() == Pagination.OFFSET
                ? offsetPages(base, spec, projectId, accessKey, secretKey, resourceType)
                : markerPages(base, spec, projectId, accessKey, secretKey, resourceType);
        if ("eip".equalsIgnoreCase(resourceType)) {
            // Huawei usually exposes only port_id on a bound EIP; resolve the
            // port's device_id so the normalizer can emit EIP -> host.
            resources = resolveEipPorts(endpoints.baseUrl("vpc", region), projectId,
                    accessKey, secretKey, resources);
        }
        return resources;
    }

    /**
     * Fills {@code instance_id} from the VPC port when the EIP only carries a
     * {@code port_id}. Only compute ports become host bindings; an ELB/NAT port
     * is deliberately left unresolved so no bogus host edge is emitted.
     */
    private List<JsonNode> resolveEipPorts(String base, String projectId, String accessKey,
                                           String secretKey, List<JsonNode> eips) {
        List<JsonNode> resolved = new ArrayList<>(eips.size());
        Map<String, JsonNode> ports = new HashMap<>();
        for (JsonNode eip : eips) {
            String portId = text(eip, "port_id");
            String instanceId = text(eip, "instance_id");
            if (instanceId != null || portId == null) {
                resolved.add(eip);
                continue;
            }
            JsonNode port = ports.computeIfAbsent(portId, id ->
                    lookupPort(base, projectId, accessKey, secretKey, id));
            String deviceId = port == null ? null : text(port, "device_id");
            String owner = port == null ? "" : port.path("device_owner").asText("");
            if (deviceId == null || !(owner.startsWith("compute") || owner.contains("ecs"))) {
                resolved.add(eip);
                continue;
            }
            ObjectNode copy = eip.deepCopy();
            copy.put("instance_id", deviceId);
            resolved.add(copy);
        }
        return resolved;
    }

    private JsonNode lookupPort(String base, String projectId, String accessKey,
                                String secretKey, String portId) {
        try {
            JsonNode body = get(base, "/v1/" + projectId + "/ports/" + encode(portId),
                    Map.of(), accessKey, secretKey, "eip-port");
            JsonNode port = body.path("port");
            return port.isObject() ? port : null;
        } catch (RuntimeException e) {
            // A failed lookup must not drop the EIP itself; it just loses the
            // host edge for this run.
            log.debug("EIP port lookup failed for {}: {}", portId, e.getMessage());
            return null;
        }
    }

    private List<JsonNode> markerPages(String base, ServiceSpec spec, String projectId,
                                       String accessKey, String secretKey, String type) {
        List<JsonNode> resources = new ArrayList<>();
        String marker = null;
        int pageSize = pageSize();
        for (int page = 0; page < maxPages(); page++) {
            Map<String, String> query = new LinkedHashMap<>();
            query.put("limit", String.valueOf(pageSize));
            if (marker != null) {
                // Marker comes from the API response, so encode it before it
                // becomes part of the query string.
                query.put("marker", encode(marker));
            }
            JsonNode body = get(base, spec.pathTemplate().formatted(projectId), query,
                    accessKey, secretKey, type);
            JsonNode array = body.path(spec.arrayField());
            if (!array.isArray() || array.isEmpty()) {
                break;
            }
            array.forEach(resources::add);
            if (array.size() < pageSize) {
                break;
            }
            String next = array.get(array.size() - 1).path("id").asText(null);
            if (next == null || next.equals(marker)) {
                break;
            }
            marker = next;        }
        return resources;
    }

    private List<JsonNode> offsetPages(String base, ServiceSpec spec, String projectId,
                                       String accessKey, String secretKey, String type) {
        List<JsonNode> resources = new ArrayList<>();
        int pageSize = pageSize();
        for (int page = 0; page < maxPages(); page++) {
            Map<String, String> query = new LinkedHashMap<>();
            query.put("limit", String.valueOf(pageSize));
            query.put("offset", String.valueOf((long) page * pageSize));
            JsonNode body = get(base, spec.pathTemplate().formatted(projectId), query,
                    accessKey, secretKey, type);
            JsonNode array = body.path(spec.arrayField());
            if (!array.isArray() || array.isEmpty()) {
                break;
            }
            array.forEach(resources::add);
            if (array.size() < pageSize) {
                break;
            }
        }
        return resources;
    }

    private JsonNode get(String base, String path, Map<String, String> query, String accessKey,
                         String secretKey, String type) {
        StringBuilder url = new StringBuilder(base).append(path);
        if (!query.isEmpty()) {
            url.append('?');
            boolean first = true;
            for (Map.Entry<String, String> entry : query.entrySet()) {
                if (!first) {
                    url.append('&');
                }
                url.append(entry.getKey()).append('=').append(entry.getValue());
                first = false;
            }
        }
        URI uri = URI.create(url.toString());
        Map<String, String> headers = HuaweiSigner.headers(uri, accessKey, secretKey);
        HttpRequest request = HttpRequest.newBuilder(uri)
                .timeout(Duration.ofSeconds(Math.max(1, properties.getLiveProbeTimeoutSeconds())))
                .header("X-Sdk-Date", headers.get("X-Sdk-Date"))
                .header("Authorization", headers.get("Authorization"))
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
                        throw new HuaweiApiException(
                                "Huawei " + type + " returned invalid JSON", e);
                    }
                }
                String message = "Huawei " + type + " returned HTTP " + status
                        + " from " + uri.getHost();
                if (status == 429 || status >= 500) {
                    last = new HuaweiApiException(message, status);
                    sleep(200L * (attempt + 1));
                    continue;
                }
                throw new HuaweiApiException(message, status);
            } catch (HuaweiApiException e) {
                throw e;
            } catch (Exception e) {
                last = new HuaweiApiException("Huawei " + type + " request failed: "
                        + e.getClass().getSimpleName(), e);
                sleep(200L * (attempt + 1));
            }
        }
        throw last == null ? new HuaweiApiException("Huawei " + type + " request failed", -1)
                : last;
    }

    private static String required(CollectContext ctx, String field) {
        String value = ctx.credentials().get(field);
        if (value == null || value.isBlank()) {
            throw new HuaweiApiException("Huawei credential " + field + " is missing", -1);
        }
        return value;
    }

    /** Rejects values that could change the URL path or host ({@code / ? # @ : %}). */
    private static void requireUrlSafe(String value, String field) {
        if (!value.matches("[A-Za-z0-9-]{1,64}")) {
            throw new HuaweiApiException("Huawei " + field
                    + " contains unsupported characters", -1);
        }
    }

    private static String encode(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8).replace("+", "%20");
    }

    private static String text(JsonNode node, String field) {
        JsonNode value = node.path(field);
        return value.isTextual() && !value.asText().isBlank() ? value.asText() : null;
    }

    private int pageSize() {
        return Math.max(1, Math.min(properties.getApiPageSize(), 1000));
    }

    private int maxPages() {
        return Math.max(1, Math.min(properties.getApiMaxPages(), 10_000));
    }

    private static void sleep(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}