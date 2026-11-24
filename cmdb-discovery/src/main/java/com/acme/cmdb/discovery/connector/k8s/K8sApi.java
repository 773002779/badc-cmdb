package com.acme.cmdb.discovery.connector.k8s;

import com.acme.cmdb.discovery.spi.CollectContext;
import com.fasterxml.jackson.databind.JsonNode;

/**
 * Adapter over the Kubernetes API (fabric8/watch in production). One call
 * returns a consistent snapshot of the cluster for the M1 collection run.
 */
public interface K8sApi {

    JsonNode snapshot(CollectContext ctx);
}