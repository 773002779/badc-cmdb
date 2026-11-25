package com.acme.cmdb.discovery.connector.huawei;

import com.acme.cmdb.discovery.spi.CollectContext;
import com.fasterxml.jackson.databind.JsonNode;

import java.util.List;

/**
 * Read-only adapter over the Huawei Cloud REST API. Keeping it behind an
 * interface lets the connector be tested against recorded fixtures without
 * network access and keeps pagination/limit/retry concerns in one place for the
 * real adapter. There is intentionally no create/update/delete method.
 */
public interface HuaweiApi {

    /**
     * @param resourceType Huawei service key: {@code ecs/vpc/subnet/eip/evs/rds/elb/sg}
     */
    List<JsonNode> list(String resourceType, CollectContext ctx);
}