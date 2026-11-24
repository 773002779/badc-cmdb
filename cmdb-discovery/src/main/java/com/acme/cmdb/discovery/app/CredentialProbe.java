package com.acme.cmdb.discovery.app;

import org.springframework.stereotype.Component;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Structural and optional live checks for provider credentials.
 *
 * <p>Format checks always run. The live probe is opt-in
 * ({@code cmdb.discovery.live-probe=true}) because CI/offline environments have
 * no cloud egress; when enabled it performs a real signed Huawei ECS request or
 * a Kubernetes {@code /version} call with a 5-second timeout. The result says
 * explicitly whether a live probe ran, so the UI never pretends a format check
 * is a connectivity proof.</p>
 */
@Component
public class CredentialProbe {

    private static final DateTimeFormatter SDK_DATE =
            DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss'Z'").withZone(ZoneOffset.UTC);
    private static final String EMPTY_SHA256 =
            "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855";

    private final DiscoveryProperties properties;
    private final HttpClient http;

    public CredentialProbe(DiscoveryProperties properties) {
        this.properties = properties;
        this.http = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(Math.max(1,
                        properties.getLiveProbeTimeoutSeconds())))
                .followRedirects(HttpClient.Redirect.NORMAL)
                .build();
    }

    public ProbeResult probe(String provider, String accountId, List<String> regions,
                             Map<String, String> credentials) {
        return switch (provider == null ? "" : provider.toLowerCase(Locale.ROOT)) {
            case "huawei" -> huawei(regions, credentials);
            case "k8s" -> k8s(credentials);
            default -> new ProbeResult(false, false, "未知的云厂商: " + provider, List.of(), Map.of());
        };
    }

    // ------------------------------------------------------------------
    // Huawei
    // ------------------------------------------------------------------

    private ProbeResult huawei(List<String> regions, Map<String, String> credentials) {
        List<String> checks = new ArrayList<>();
        String ak = credentials.get("access_key");
        String sk = credentials.get("secret_key");
        String projectId = credentials.get("project_id");
        if (ak == null || ak.length() < 10) {
            return new ProbeResult(false, false, "Access Key 格式不正确", checks, Map.of());
        }
        checks.add("Access Key 已填写");
        if (sk == null || sk.length() < 20) {
            return new ProbeResult(false, false, "Secret Key 格式不正确", checks, Map.of());
        }
        checks.add("Secret Key 已填写");
        if (regions.isEmpty()) {
            return new ProbeResult(false, false, "至少选择一个区域", checks, Map.of());
        }
        String region = regions.get(0);
        if (!region.matches("[a-z0-9-]+")) {
            return new ProbeResult(false, false, "区域格式不正确: " + region, checks, Map.of());
        }
        checks.add("区域 " + region + " 格式正确");

        if (!properties.isLiveProbe()) {
            checks.add("实时连通性探测未启用");
            return new ProbeResult(true, false,
                    "凭证格式校验通过；实时探测未启用（cmdb.discovery.live-probe=false）",
                    checks, Map.of("live_probe", false));
        }
        if (projectId == null || projectId.isBlank()) {
            checks.add("未提供项目 ID，已跳过实时探测");
            return new ProbeResult(true, false,
                    "凭证格式校验通过；未提供项目 ID，无法执行实时探测", checks,
                    Map.of("live_probe", false));
        }
        if (!projectId.matches("[A-Za-z0-9]{8,64}")) {
            return new ProbeResult(false, false, "项目 ID 格式不正确", checks, Map.of());
        }

        long start = System.nanoTime();
        try {
            String host = "ecs." + region + ".myhuaweicloud.com";
            String path = "/v1/" + projectId + "/cloudservers/detail";
            String date = SDK_DATE.format(ZonedDateTime.now(ZoneOffset.UTC));
            String signedHeaders = "host;x-sdk-date";
            String canonicalHeaders = "host:" + host + "\nx-sdk-date:" + date + "\n";
            String canonicalRequest = "GET\n" + path + "\n" + "limit=1" + "\n"
                    + canonicalHeaders + "\n" + signedHeaders + "\n" + EMPTY_SHA256;
            String stringToSign = "SDK-HMAC-SHA256\n" + date + "\n"
                    + sha256Hex(canonicalRequest);
            String signature = hmacSha256Hex(sk, stringToSign);
            String authorization = "SDK-HMAC-SHA256 Access=" + ak
                    + ", SignedHeaders=" + signedHeaders + ", Signature=" + signature;

            HttpRequest request = HttpRequest.newBuilder(URI.create("https://" + host + path
                            + "?limit=1"))
                    .timeout(Duration.ofSeconds(properties.getLiveProbeTimeoutSeconds()))
                    .header("X-Sdk-Date", date)
                    .header("Authorization", authorization)
                    .GET()
                    .build();
            HttpResponse<String> response = http.send(request,
                    HttpResponse.BodyHandlers.ofString());
            long elapsed = (System.nanoTime() - start) / 1_000_000;
            Map<String, Object> details = new LinkedHashMap<>();
            details.put("live_probe", true);
            details.put("http_status", response.statusCode());
            details.put("elapsed_ms", elapsed);
            details.put("endpoint", host);
            if (response.statusCode() / 100 == 2) {
                checks.add("实时探测成功 (HTTP " + response.statusCode() + ")");
                return new ProbeResult(true, true, "连接成功，凭证有效", checks, details);
            }
            String reason = switch (response.statusCode()) {
                case 401, 403 -> "鉴权失败，请检查 Access Key / Secret Key";
                case 404 -> "项目 ID 或区域不正确";
                case 429 -> "云 API 限流，请稍后重试";
                default -> "云 API 返回 HTTP " + response.statusCode();
            };
            checks.add(reason);
            return new ProbeResult(false, true, reason, checks, details);
        } catch (Exception e) {
            checks.add("实时探测失败: " + e.getMessage());
            return new ProbeResult(false, true,
                    "无法连接到华为云 API: " + e.getMessage(), checks,
                    Map.of("live_probe", true));
        }
    }

    // ------------------------------------------------------------------
    // Kubernetes
    // ------------------------------------------------------------------

    private ProbeResult k8s(Map<String, String> credentials) {
        List<String> checks = new ArrayList<>();
        String apiServer = credentials.get("api_server");
        String token = credentials.get("token");
        if (apiServer == null || !apiServer.matches("https?://[^\\s]+")) {
            return new ProbeResult(false, false, "API Server 必须是 http(s) 地址", checks, Map.of());
        }
        checks.add("API Server 地址格式正确");
        if (token == null || token.length() < 16) {
            return new ProbeResult(false, false, "Bearer Token 格式不正确", checks, Map.of());
        }
        checks.add("Bearer Token 已填写");

        if (!properties.isLiveProbe()) {
            checks.add("实时连通性探测未启用");
            return new ProbeResult(true, false,
                    "凭证格式校验通过；实时探测未启用（cmdb.discovery.live-probe=false）",
                    checks, Map.of("live_probe", false));
        }
        if ("true".equalsIgnoreCase(credentials.get("insecure_skip_tls_verify"))) {
            checks.add("已忽略 insecure_skip_tls_verify（JDK 客户端始终校验证书）");
        }
        long start = System.nanoTime();
        try {
            String base = apiServer.endsWith("/")
                    ? apiServer.substring(0, apiServer.length() - 1) : apiServer;
            HttpRequest request = HttpRequest.newBuilder(URI.create(base + "/version"))
                    .timeout(Duration.ofSeconds(properties.getLiveProbeTimeoutSeconds()))
                    .header("Authorization", "Bearer " + token)
                    .GET()
                    .build();
            HttpResponse<String> response = http.send(request,
                    HttpResponse.BodyHandlers.ofString());
            long elapsed = (System.nanoTime() - start) / 1_000_000;
            Map<String, Object> details = new LinkedHashMap<>();
            details.put("live_probe", true);
            details.put("http_status", response.statusCode());
            details.put("elapsed_ms", elapsed);
            details.put("endpoint", base);
            if (response.statusCode() / 100 == 2) {
                checks.add("实时探测成功 (HTTP " + response.statusCode() + ")");
                return new ProbeResult(true, true, "连接成功，集群可达", checks, details);
            }
            String reason = response.statusCode() == 401 || response.statusCode() == 403
                    ? "Token 被拒绝" : "集群返回 HTTP " + response.statusCode();
            checks.add(reason);
            return new ProbeResult(false, true, reason, checks, details);
        } catch (Exception e) {
            checks.add("实时探测失败: " + e.getMessage());
            return new ProbeResult(false, true,
                    "无法连接到集群 API: " + e.getMessage(), checks, Map.of("live_probe", true));
        }
    }

    private static String sha256Hex(String value) {
        try {
            return java.util.HexFormat.of().formatHex(java.security.MessageDigest
                    .getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }

    private static String hmacSha256Hex(String key, String value) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(key.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            return java.util.HexFormat.of().formatHex(
                    mac.doFinal(value.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception e) {
            throw new IllegalStateException("HmacSHA256 unavailable", e);
        }
    }

    public record ProbeResult(boolean ok, boolean live, String message, List<String> checks,
                              Map<String, Object> details) {
    }
}