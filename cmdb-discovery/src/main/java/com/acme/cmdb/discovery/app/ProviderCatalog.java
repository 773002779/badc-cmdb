package com.acme.cmdb.discovery.app;

import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import com.fasterxml.jackson.databind.annotation.JsonNaming;
import org.springframework.stereotype.Component;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Provider catalogue rendered by the "add cloud account" form. Keeping the
 * field metadata server-side means the UI never hard-codes provider specifics
 * and a new provider only needs a catalogue entry plus a probe.
 */
@Component
public class ProviderCatalog {

    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    public record CredentialField(String name, String label, String type, boolean required,
                                  boolean secret, String placeholder, String help) {
    }

    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    public record ProviderSpec(String code, String name, String description,
                               List<CredentialField> fields, List<String> resourceTypes,
                               boolean regionRequired, List<String> suggestedRegions) {
    }

    private final Map<String, ProviderSpec> specs;

    public ProviderCatalog() {
        Map<String, ProviderSpec> map = new LinkedHashMap<>();
        map.put("huawei", new ProviderSpec("huawei", "华为云",
                "ECS / VPC / Subnet / EIP / EVS / RDS / ELB / 安全组",
                List.of(
                        new CredentialField("access_key", "Access Key", "text", true, false,
                                "AK...", "IAM 访问密钥 ID"),
                        new CredentialField("secret_key", "Secret Key", "password", true, true,
                                "SK...", "仅用于加密存储，永不回显"),
                        new CredentialField("project_id", "项目 ID", "text", true, false,
                                "华为云项目 ID", "区域 API 路径需要；例如 0a1b...")),
                List.of("cloud_host", "vpc", "subnet", "eip", "cloud_disk", "rds",
                        "load_balancer", "security_group"),
                true,
                List.of("cn-north-4", "cn-north-1", "cn-east-3", "cn-south-1",
                        "cn-southwest-2", "ap-southeast-1")));
        map.put("k8s", new ProviderSpec("k8s", "Kubernetes",
                "Cluster / Node / Workload / Pod / Service / Ingress / PVC",
                List.of(
                        new CredentialField("api_server", "API Server", "text", true, false,
                                "https://10.0.0.1:6443", "集群 API 地址"),
                        new CredentialField("token", "Bearer Token", "password", true, true,
                                "ServiceAccount token", "仅用于加密存储，永不回显"),
                        new CredentialField("cluster_name", "集群名称", "text", false, false,
                                "可选，显示用", "默认使用账号 ID"),
                        new CredentialField("insecure_skip_tls_verify", "跳过 TLS 校验",
                                "select", false, false, "false", "仅用于自签名测试集群")),
                List.of("k8s_cluster", "k8s_node", "k8s_workload", "k8s_pod",
                        "k8s_service", "k8s_ingress", "k8s_pvc"),
                true,
                List.of("default")));
        this.specs = Map.copyOf(map);
    }

    public List<ProviderSpec> all() {
        return List.copyOf(specs.values());
    }

    public ProviderSpec get(String provider) {
        return provider == null ? null : specs.get(provider.toLowerCase(Locale.ROOT));
    }
}