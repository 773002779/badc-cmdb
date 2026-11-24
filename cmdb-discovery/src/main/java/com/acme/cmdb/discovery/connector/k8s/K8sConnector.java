package com.acme.cmdb.discovery.connector.k8s;

import com.acme.cmdb.discovery.spi.CloudConnector;
import com.acme.cmdb.discovery.spi.CollectContext;
import com.acme.cmdb.discovery.spi.RawResource;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.stereotype.Component;

import java.util.stream.Stream;

/**
 * Kubernetes connector (M1 Task 9): one snapshot per run, normalized to
 * cluster/node/workload/pod/service/ingress/PVC CIs and ownerRef/selector
 * relations. The bean exists only when a {@link K8sApi} adapter is configured.
 */
@Component
@ConditionalOnBean(K8sApi.class)
public class K8sConnector implements CloudConnector {

    private final K8sApi api;
    private final K8sNormalizer normalizer;

    public K8sConnector(K8sApi api) {
        this(api, new K8sNormalizer());
    }

    public K8sConnector(K8sApi api, K8sNormalizer normalizer) {
        this.api = api;
        this.normalizer = normalizer;
    }

    @Override
    public String provider() {
        return "k8s";
    }

    @Override
    public Stream<RawResource> list(CollectContext ctx) {
        return normalizer.normalize(api.snapshot(ctx), ctx).stream();
    }
}