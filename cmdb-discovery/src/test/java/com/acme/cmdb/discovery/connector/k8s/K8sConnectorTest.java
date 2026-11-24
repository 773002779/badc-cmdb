package com.acme.cmdb.discovery.connector.k8s;

import com.acme.cmdb.discovery.spi.CollectContext;
import com.acme.cmdb.discovery.spi.RawRelation;
import com.acme.cmdb.discovery.spi.RawResource;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/** Fixture-driven K8s normalization tests. */
class K8sConnectorTest {

    private final K8sConnector connector = new K8sConnector(new K8sFixtureApi());
    private final CollectContext ctx = new CollectContext(1, 1, "k8s", "cluster-uid-1",
            "cluster-uid-1", "cluster", "full", null, Map.of(), cursor -> {
    });
    private final List<RawResource> resources = connector.list(ctx).toList();

    @Test
    void maps_pods_to_workload_and_node_via_owner_ref() {
        RawResource pod = byId("pod-uid-1");
        assertThat(pod.resourceType()).isEqualTo("k8s_pod");
        assertThat(pod.attrs()).containsEntry("pod_uid", "pod-uid-1")
                .containsEntry("namespace", "aaa")
                .containsEntry("kind", "Deployment")
                .containsEntry("phase", "Running")
                .containsEntry("ip", "10.20.1.11");
        assertThat(pod.relations()).contains(
                RawRelation.of("RUNS_ON", "k8s_pod", "pod-uid-1", "k8s_node", "node-uid-1"),
                RawRelation.of("MOUNTS", "k8s_pod", "pod-uid-1", "k8s_pvc", "pvc-uid-1"));

        RawResource workload = byId("wl-uid-1");
        assertThat(workload.resourceType()).isEqualTo("k8s_workload");
        assertThat(workload.attrs()).containsEntry("kind", "Deployment")
                .containsEntry("replicas", 2)
                .containsEntry("image", "registry/order-api:1.2.3");
        assertThat(workload.relations()).contains(
                RawRelation.of("DEPLOYS", "k8s_workload", "wl-uid-1", "k8s_pod", "pod-uid-1"));
    }

    @Test
    void terminated_pods_outside_retention_are_sampled_away() {
        assertThat(resources).extracting(RawResource::resourceId)
                .doesNotContain("pod-uid-old");
        assertThat(resources).filteredOn(r -> r.resourceType().equals("k8s_pod"))
                .hasSize(1);
    }

    @Test
    void namespace_maps_to_system_tag() {
        assertThat(byId("pod-uid-1").tags()).containsEntry("system", "aaa");
        assertThat(byId("svc-uid-1").tags()).containsEntry("system", "aaa");
        assertThat(byId("pvc-uid-1").tags()).containsEntry("system", "aaa");
    }

    @Test
    void maps_cluster_node_service_ingress_and_pvc() {
        RawResource cluster = byId("cluster-uid-1");
        assertThat(cluster.attrs()).containsEntry("cluster_id", "cluster-uid-1")
                .containsEntry("version", "v1.29.3")
                .containsEntry("network_mode", "overlay")
                .containsEntry("node_count", 1);
        assertThat(cluster.relations()).contains(
                RawRelation.of("CONTAINS", "k8s_cluster", "cluster-uid-1", "k8s_node",
                        "node-uid-1"));

        RawResource node = byId("node-uid-1");
        assertThat(node.attrs()).containsEntry("node_name", "node-1")
                .containsEntry("ip", "10.20.0.11")
                .containsEntry("status", "ready");

        RawResource service = byId("svc-uid-1");
        assertThat(service.attrs()).containsEntry("service_type", "ClusterIP")
                .containsEntry("cluster_ip", "10.20.2.10");
        assertThat(service.relations()).contains(
                RawRelation.of("CONNECTS_TO", "k8s_service", "svc-uid-1", "k8s_workload",
                        "wl-uid-1"));

        RawResource ingress = byId("ing-uid-1");
        assertThat(ingress.attrs()).containsEntry("service_name", "order-svc");
        assertThat(ingress.relations()).contains(
                RawRelation.of("CONNECTS_TO", "k8s_ingress", "ing-uid-1", "k8s_service",
                        "svc-uid-1"));

        RawResource pvc = byId("pvc-uid-1");
        assertThat(pvc.attrs()).containsEntry("pvc_name", "order-data")
                .containsEntry("storage_class", "csi-disk")
                .containsEntry("capacity_gb", 100)
                .containsEntry("phase", "Bound");
    }

    private RawResource byId(String id) {
        return resources.stream().filter(resource -> resource.resourceId().equals(id))
                .findFirst()
                .orElseThrow(() -> new AssertionError("resource not found: " + id));
    }
}