package com.acme.cmdb.common.security;

/**
 * Field-level read decision for sensitive CI attributes (FR-SEC-03).
 *
 * <p>The query API denies every sensitive attribute unless a policy explicitly
 * allows it, so an RBAC-unaware deployment never leaks sensitive values. Task 10
 * wires the real policy to the caller's roles; the interface lives here (and not
 * in {@code cmdb-openapi}) so {@code cmdb-security} can implement it without a
 * dependency cycle.</p>
 */
@FunctionalInterface
public interface SensitiveAttributePolicy {

    /**
     * @param typeCode      CI type that declares the attribute
     * @param attributeCode attribute code, e.g. {@code private_ip}
     * @return true when the current caller may read the value
     */
    boolean canRead(String typeCode, String attributeCode);
}