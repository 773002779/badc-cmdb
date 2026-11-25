package com.acme.cmdb.discovery.connector.k8s;

import com.acme.cmdb.discovery.spi.CollectContext;
import com.fasterxml.jackson.databind.JsonNode;

/**
 * Read-only adapter over the Kubernetes API. One call returns a consistent
 * snapshot of the cluster for the M1 collection run, using list calls only.
 */
public interface K8sApi {

    JsonNode snapshot(CollectContext ctx);
}