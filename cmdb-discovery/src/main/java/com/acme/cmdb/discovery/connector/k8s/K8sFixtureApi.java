package com.acme.cmdb.discovery.connector.k8s;

import com.acme.cmdb.discovery.spi.CollectContext;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.io.InputStream;

/** Fixture-mode snapshot reader: {@code /fixtures/k8s/cluster-snapshot.json}. */
public class K8sFixtureApi implements K8sApi {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String DEFAULT_PATH = "/fixtures/k8s/cluster-snapshot.json";

    private final String resourcePath;

    public K8sFixtureApi() {
        this(DEFAULT_PATH);
    }

    public K8sFixtureApi(String resourcePath) {
        this.resourcePath = resourcePath;
    }

    @Override
    public JsonNode snapshot(CollectContext ctx) {
        try (InputStream in = K8sFixtureApi.class.getResourceAsStream(resourcePath)) {
            if (in == null) {
                throw new IllegalStateException("K8s fixture not found: " + resourcePath);
            }
            return JSON.readTree(in);
        } catch (IOException e) {
            throw new IllegalStateException("Cannot read K8s fixture " + resourcePath, e);
        }
    }
}