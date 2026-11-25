package com.acme.cmdb.discovery.connector.huawei;

/** Resolves the region-specific Huawei service host; overridable in tests. */
@FunctionalInterface
public interface HuaweiEndpointResolver {

    String baseUrl(String service, String region);

    static HuaweiEndpointResolver huaweiCloud() {
        return (service, region) -> "https://" + service + "." + region + ".myhuaweicloud.com";
    }
}