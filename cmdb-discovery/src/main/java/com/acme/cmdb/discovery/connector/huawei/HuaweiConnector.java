package com.acme.cmdb.discovery.connector.huawei;

import com.acme.cmdb.discovery.spi.CloudConnector;
import com.acme.cmdb.discovery.spi.CollectContext;
import com.acme.cmdb.discovery.spi.RawResource;
import com.fasterxml.jackson.databind.JsonNode;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;

/**
 * Huawei Cloud connector (M1 Task 8). It normalizes the eight M1 resource
 * services into unified CI types; the SDK/network details live behind
 * {@link HuaweiApi}. The bean only exists when a {@code HuaweiApi} bean is
 * configured, so a fixture-only or no-cloud deployment stays clean.
 */
@Component
@ConditionalOnBean(HuaweiApi.class)
public class HuaweiConnector implements CloudConnector {

    public static final List<String> RESOURCE_TYPES = List.of(
            "ecs", "vpc", "subnet", "eip", "evs", "rds", "elb", "sg");

    private final HuaweiApi api;
    private final HuaweiResourceNormalizer normalizer;

    public HuaweiConnector(HuaweiApi api) {
        this(api, new HuaweiResourceNormalizer());
    }

    public HuaweiConnector(HuaweiApi api, HuaweiResourceNormalizer normalizer) {
        this.api = api;
        this.normalizer = normalizer;
    }

    @Override
    public String provider() {
        return "huawei";
    }

    @Override
    public Stream<RawResource> list(CollectContext ctx) {
        List<RawResource> resources = new ArrayList<>();
        for (String type : RESOURCE_TYPES) {
            for (JsonNode node : api.list(type, ctx)) {
                normalizer.normalize(type, node, ctx).ifPresent(resources::add);
            }
        }
        return resources.stream();
    }
}