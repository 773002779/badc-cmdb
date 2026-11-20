package com.acme.cmdb.model.domain;

/**
 * A CI type of the configurable meta model.
 *
 * <p>Types form a single-inheritance tree through {@link #parentId()}; the
 * {@link #level()} column is the depth in that tree starting at 1, which keeps
 * subtree queries cheap.</p>
 *
 * @param id            surrogate key ({@code null} before insert)
 * @param code          stable, unique, machine-readable code ({@code k8s_pod})
 * @param name          display name ({@code Pod})
 * @param parentId      parent type id, {@code null} for a root type
 * @param level         inheritance depth, 1 for a root type
 * @param enabled       whether new CIs of this type may be created
 * @param schemaVersion version of the attribute layout
 * @param icon          optional UI icon key
 * @param description   free-form description
 */
public record CiType(
        Long id,
        String code,
        String name,
        Long parentId,
        int level,
        boolean enabled,
        int schemaVersion,
        String icon,
        String description) {

    public boolean isRoot() {
        return parentId == null;
    }
}