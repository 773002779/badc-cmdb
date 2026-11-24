package com.acme.cmdb.discovery.connector.huawei;

import com.acme.cmdb.discovery.spi.CollectContext;
import com.acme.cmdb.discovery.spi.RawRelation;
import com.acme.cmdb.discovery.spi.RawResource;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/** Fixture-driven normalization tests; no real Huawei API is called. */
class HuaweiConnectorTest {

    private final HuaweiConnector connector =
            new HuaweiConnector(new HuaweiFixtureApi());
    private final CollectContext ctx = new CollectContext(1, 1, "huawei", "123456",
            "cn-north-4", "ecs", "full", null, Map.of(), cursor -> {
    });

    @Test
    void normalizes_ecs_fixture() {
        RawResource ecs = byId("i-1");

        assertThat(ecs.resourceType()).isEqualTo("cloud_host");
        assertThat(ecs.name()).isEqualTo("prod-01");
        assertThat(ecs.attrs()).containsEntry("instance_id", "i-1")
                .containsEntry("spec", "c6.large.2")
                .containsEntry("image", "img-centos-79")
                .containsEntry("status", "running")
                .containsEntry("private_ip", "10.20.30.40")
                .containsEntry("public_ip", "49.0.0.10")
                .containsEntry("zone", "cn-north-4a");
        assertThat(ecs.tags()).containsEntry("system", "aaa").containsEntry("env", "prod");
    }

    @Test
    void missing_fields_become_unknown_not_exceptions() {
        RawResource ecs = byId("i-2");

        assertThat(ecs.attrs()).containsEntry("spec", "unknown")
                .containsEntry("image", "unknown")
                .containsEntry("zone", "unknown")
                .doesNotContainKey("public_ip")
                .containsEntry("status", "stopped");
    }

    @Test
    void maps_eip_binding_to_candidate_relation() {
        RawResource eip = byId("eip-1");

        assertThat(eip.resourceType()).isEqualTo("eip");
        assertThat(eip.attrs()).containsEntry("address", "49.0.0.10")
                .containsEntry("bound_to", "i-1");
        assertThat(eip.relations()).containsExactly(
                RawRelation.of("CONNECTS_TO", "eip", "eip-1", "cloud_host", "i-1"));
    }

    @Test
    void covers_all_eight_m1_resource_services() {
        List<RawResource> resources = connector.list(ctx).toList();

        assertThat(resources).hasSize(9);
        assertThat(resources).extracting(RawResource::resourceType).contains(
                "cloud_host", "vpc", "subnet", "eip", "cloud_disk", "rds",
                "load_balancer", "security_group");
        assertThat(byId("rds-1").attrs()).containsEntry("engine", "mysql")
                .containsEntry("engine_version", "8.0")
                .containsEntry("endpoint", "10.20.30.50")
                .containsEntry("port", 3306);
        assertThat(byId("vol-1").attrs()).containsEntry("size_gb", 200)
                .containsEntry("disk_type", "ssd")
                .containsEntry("mount_point", "/dev/sdb");
    }

    @Test
    void rerun_produces_the_same_normalized_resources() {
        assertThat(connector.list(ctx).toList()).isEqualTo(connector.list(ctx).toList());
    }

    private RawResource byId(String id) {
        return connector.list(ctx).filter(resource -> resource.resourceId().equals(id))
                .findFirst()
                .orElseThrow(() -> new AssertionError("resource not found: " + id));
    }
}