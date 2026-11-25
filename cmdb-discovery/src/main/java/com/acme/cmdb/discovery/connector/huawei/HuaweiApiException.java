package com.acme.cmdb.discovery.connector.huawei;

/** A non-2xx or malformed response from the Huawei Cloud API. */
public class HuaweiApiException extends RuntimeException {

    private final int status;

    public HuaweiApiException(String message, int status) {
        super(message);
        this.status = status;
    }

    public HuaweiApiException(String message, Throwable cause) {
        super(message, cause);
        this.status = -1;
    }

    public int status() {
        return status;
    }
}