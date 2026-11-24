package com.acme.cmdb.graph;

/** The graph store cannot serve the request; callers must degrade, not 500. */
public class GraphUnavailableException extends RuntimeException {

    public GraphUnavailableException(String message, Throwable cause) {
        super(message, cause);
    }
}