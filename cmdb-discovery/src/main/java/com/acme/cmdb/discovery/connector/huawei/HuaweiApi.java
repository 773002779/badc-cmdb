package com.acme.cmdb.discovery.connector.huawei;

import com.acme.cmdb.discovery.spi.CollectContext;
import com.fasterxml.jackson.databind.JsonNode;

import java.util.List;

/**
 * Thin adapter over the Huawei Cloud SDK. Keeping it behind an interface lets
 * the connector be tested against recorded fixtures without network access and
 * keeps pagination/limit/retry concerns in one place for the real adapter.
 */
public interface HuaweiApi {

    /**
     * @param resourceType Huawei service key: {@code ecs/vpc/subnet/eip/evs/rds/elb/sg}
     */
    List<JsonNode> list(String resourceType, CollectContext ctx);
}