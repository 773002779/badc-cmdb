package com.acme.cmdb.discovery.connector.k8s;

/** A non-2xx or malformed response from the Kubernetes API. */
public class K8sApiException extends RuntimeException {

    private final int status;

    public K8sApiException(String message, int status) {
        super(message);
        this.status = status;
    }

    public K8sApiException(String message, Throwable cause) {
        super(message, cause);
        this.status = -1;
    }

    public int status() {
        return status;
    }
}