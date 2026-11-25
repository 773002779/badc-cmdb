package com.acme.cmdb.discovery.connector;

import com.acme.cmdb.discovery.app.DiscoveryProperties;
import com.acme.cmdb.discovery.connector.huawei.HuaweiConnector;
import com.acme.cmdb.discovery.connector.huawei.HuaweiHttpApi;
import com.acme.cmdb.discovery.connector.k8s.K8sConnector;
import com.acme.cmdb.discovery.connector.k8s.K8sHttpApi;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Wires the production cloud connectors.
 *
 * <p>Both are on by default. Tests that use fixture adapters set
 * {@code cmdb.discovery.huawei.enabled=false} /
 * {@code cmdb.discovery.k8s.enabled=false} to avoid two connectors claiming the
 * same provider. A deployment without cloud egress can disable them
 * individually.</p>
 */
@Configuration
public class DiscoveryConnectorConfiguration {

    @Bean
    @ConditionalOnProperty(prefix = "cmdb.discovery.huawei", name = "enabled",
            havingValue = "true", matchIfMissing = true)
    public HuaweiConnector huaweiConnector(DiscoveryProperties properties) {
        return new HuaweiConnector(new HuaweiHttpApi(properties));
    }

    @Bean
    @ConditionalOnProperty(prefix = "cmdb.discovery.k8s", name = "enabled",
            havingValue = "true", matchIfMissing = true)
    public K8sConnector k8sConnector(DiscoveryProperties properties) {
        return new K8sConnector(new K8sHttpApi(properties));
    }
}