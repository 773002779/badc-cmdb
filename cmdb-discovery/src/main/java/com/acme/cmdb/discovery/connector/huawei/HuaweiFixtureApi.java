package com.acme.cmdb.discovery.connector.huawei;

import com.acme.cmdb.discovery.spi.CollectContext;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;

/**
 * Fixture-mode adapter: reads {@code /fixtures/huawei/<type>.json} from the
 * classpath. Used by tests and local demos; production provides an SDK-backed
 * {@link HuaweiApi} bean instead.
 */
public class HuaweiFixtureApi implements HuaweiApi {

    private static final ObjectMapper JSON = new ObjectMapper();

    private final String basePath;

    public HuaweiFixtureApi() {
        this("/fixtures/huawei/");
    }

    public HuaweiFixtureApi(String basePath) {
        this.basePath = basePath.endsWith("/") ? basePath : basePath + "/";
    }

    @Override
    public List<JsonNode> list(String resourceType, CollectContext ctx) {
        String resource = basePath + resourceType + ".json";
        try (InputStream in = HuaweiFixtureApi.class.getResourceAsStream(resource)) {
            if (in == null) {
                return List.of();
            }
            JsonNode root = JSON.readTree(in);
            JsonNode array = root.isArray() ? root : root.path(resourceType);
            if (!array.isArray()) {
                return List.of();
            }
            List<JsonNode> items = new ArrayList<>(array.size());
            array.forEach(items::add);
            return items;
        } catch (IOException e) {
            throw new IllegalStateException("Cannot read Huawei fixture " + resource, e);
        }
    }
}