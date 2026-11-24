package com.acme.cmdb.api;

import com.acme.cmdb.api.dto.CiDetailView;
import com.acme.cmdb.api.dto.CiView;
import com.acme.cmdb.common.error.CmdbException;
import com.acme.cmdb.common.security.SensitiveAttributePolicy;
import com.acme.cmdb.model.app.ModelService;
import com.acme.cmdb.model.domain.AttrDef;
import com.acme.cmdb.model.domain.CiType;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

/**
 * Removes sensitive attributes the caller may not read (FR-SEC-03 / API design
 * 1.1) and reports their codes in {@code masked}.
 *
 * <p>Policy is deny-by-default: without a {@link SensitiveAttributePolicy} bean
 * every attribute declared {@code sensitive} is hidden, including for
 * administrators. Task 10 supplies the role-aware policy.</p>
 */
@Component
public class FieldMasker {

    private static final SensitiveAttributePolicy DENY_ALL = (typeCode, attributeCode) -> false;

    private final ModelService modelService;
    private final ObjectProvider<SensitiveAttributePolicy> policies;

    public FieldMasker(ModelService modelService, ObjectProvider<SensitiveAttributePolicy> policies) {
        this.modelService = modelService;
        this.policies = policies;
    }

    public CiView mask(CiView view) {
        Masked masked = mask(view.type(), view.attrs());
        return new CiView(view.id(), view.type(), view.name(), view.status(), view.env(),
                view.ownerId(), view.orgUnitId(), masked.attrs(), view.tags(), masked.codes(),
                view.qualityScore(), view.confidence(), view.source(), view.version(),
                view.updatedAt());
    }

    public CiDetailView mask(CiDetailView view) {
        Masked masked = mask(view.type(), view.attrs());
        return new CiDetailView(view.id(), view.type(), view.name(), view.uniqueKey(),
                view.status(), view.env(), view.ownerId(), view.orgUnitId(), masked.attrs(),
                view.tags(), masked.codes(), view.qualityScore(), view.confidence(),
                view.source(), view.version(), view.createdAt(), view.updatedAt());
    }

    /** Permission-filtered attribute map, used for history snapshots. */
    public Map<String, Object> filter(String typeCode, Map<String, Object> attrs) {
        return mask(typeCode, attrs).attrs();
    }

    private Masked mask(String typeCode, Map<String, Object> attrs) {
        Set<String> sensitive = sensitiveCodes(typeCode);
        if (sensitive.isEmpty() || !containsAny(attrs, sensitive)) {
            return new Masked(attrs, List.of());
        }
        SensitiveAttributePolicy policy = policies.orderedStream().findFirst().orElse(DENY_ALL);
        Map<String, Object> visible = new LinkedHashMap<>(attrs);
        List<String> masked = new ArrayList<>();
        for (String code : sensitive) {
            if (visible.containsKey(code) && !policy.canRead(typeCode, code)) {
                visible.remove(code);
                masked.add(code);
            }
        }
        return new Masked(visible, List.copyOf(masked));
    }

    private Set<String> sensitiveCodes(String typeCode) {
        try {
            CiType type = modelService.getType(typeCode);
            Set<String> codes = new TreeSet<>();
            for (AttrDef attr : modelService.attrsOf(type.id())) {
                if (attr.sensitive()) {
                    codes.add(attr.code());
                }
            }
            return codes;
        } catch (CmdbException e) {
            // A CI whose type disappeared must not fail the read; no attribute
            // definition means nothing can be classified as sensitive.
            return Set.of();
        }
    }

    private static boolean containsAny(Map<String, Object> attrs, Set<String> codes) {
        for (String code : codes) {
            if (attrs.containsKey(code)) {
                return true;
            }
        }
        return false;
    }

    private record Masked(Map<String, Object> attrs, List<String> codes) {
    }
}