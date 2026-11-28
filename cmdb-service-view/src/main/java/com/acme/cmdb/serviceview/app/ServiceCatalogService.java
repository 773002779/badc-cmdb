package com.acme.cmdb.serviceview.app;

import com.acme.cmdb.common.error.CmdbException;
import com.acme.cmdb.common.error.ErrorCode;
import com.acme.cmdb.core.app.CiDetail;
import com.acme.cmdb.core.app.CiPage;
import com.acme.cmdb.core.app.CiQuery;
import com.acme.cmdb.core.app.CiQueryService;
import com.acme.cmdb.core.app.CiSummary;
import com.acme.cmdb.core.app.CiWriteCommand;
import com.acme.cmdb.core.app.CiWriteResult;
import com.acme.cmdb.core.app.CiWriteService;
import com.acme.cmdb.core.app.CursorPage;
import com.acme.cmdb.core.app.RelationService;
import com.acme.cmdb.core.domain.Relation;
import org.springframework.stereotype.Service;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Service catalogue and blueprint read model (M2-4).
 *
 * <p>Services are CIs of type {@code service}; the business hierarchy is the
 * {@code CONTAINS} relation (business line -> system -> module/application ->
 * service) and runtime resources are the service's outgoing relations
 * ({@code RUNS_ON}, {@code DEPENDS_ON}, {@code MOUNTS}, {@code CONNECTS_TO}).
 * The blueprint therefore needs no separate {@code org_unit} table and stays
 * consistent with the single CI write path.</p>
 */
@Service
public class ServiceCatalogService {

    public static final String SERVICE_TYPE = "service";
    private static final String SOURCE_MANUAL = "manual";
    private static final String CONTAINS = "CONTAINS";
    private static final String DEPENDS_ON = "DEPENDS_ON";
    private static final String RUNS_ON = "RUNS_ON";
    private static final Set<String> OFFLINE_STATUSES = Set.of("offline", "error", "stopped");
    private static final Set<String> HIERARCHY_TYPES =
            Set.of("business_line", "system", "module", "application");

    private final CiQueryService ciQueryService;
    private final CiWriteService ciWriteService;
    private final RelationService relationService;

    public ServiceCatalogService(CiQueryService ciQueryService, CiWriteService ciWriteService,
                                 RelationService relationService) {
        this.ciQueryService = ciQueryService;
        this.ciWriteService = ciWriteService;
        this.relationService = relationService;
    }

    public ServicePage list(ServiceQuery query, CursorPage page) {
        CiQuery ciQuery = new CiQuery(List.of(SERVICE_TYPE), List.of(), query.env(), null, null,
                Map.of(), null, query.q(), null);
        CiPage ciPage = ciQueryService.list(ciQuery, page);
        List<ServiceCard> cards = new ArrayList<>();
        for (CiSummary summary : ciPage.items()) {
            cards.add(card(summary));
        }
        if (query.incompleteOnly()) {
            cards.removeIf(card -> card.gaps().isEmpty());
        }
        return new ServicePage(cards, ciPage.nextCursor(), ciPage.hasMore());
    }

    public ServiceDetail detail(UUID serviceId) {
        CiDetail service = requireService(serviceId);
        Analysis analysis = analyze(service);
        return new ServiceDetail(toCard(service, analysis), service.attrs(), service.tags(),
                service.version());
    }

    public ServiceBlueprint blueprint(UUID serviceId) {
        CiDetail service = requireService(serviceId);
        Analysis analysis = analyze(service);
        return new ServiceBlueprint(service.id(), code(service), service.name(), service.env(),
                service.status(), owner(service), slaLevel(service),
                analysis.score.value(), analysis.score.gaps(),
                List.copyOf(analysis.lines), List.copyOf(analysis.systems),
                List.copyOf(analysis.modules), List.copyOf(analysis.applications),
                List.copyOf(analysis.resources), List.copyOf(analysis.dependencies),
                List.copyOf(analysis.callers));
    }

    /** Flattened runtime resources + declared dependencies of one service. */
    public List<BlueprintNode> cis(UUID serviceId) {
        Analysis analysis = analyze(requireService(serviceId));
        List<BlueprintNode> nodes = new ArrayList<>(analysis.resources);
        nodes.addAll(analysis.dependencies);
        return List.copyOf(nodes);
    }

    /**
     * Metadata edit through the single write path, so locks, optimistic
     * versioning, history and audit all apply exactly as for any other CI.
     */
    public ServiceDetail update(UUID serviceId, ServiceUpdateCommand command) {
        CiDetail existing = requireService(serviceId);
        String name = command.name() == null || command.name().isBlank()
                ? existing.name() : command.name().trim();
        CiWriteResult result = ciWriteService.write(new CiWriteCommand(
                SOURCE_MANUAL, SERVICE_TYPE, existing.uniqueKey(), name, command.attrs(),
                Map.of(), command.operator(), List.of(), command.expectedVersion(), null,
                command.env(), null, null, command.requestId()));
        CiDetail updated = ciQueryService.get(result.ciId());
        Analysis analysis = analyze(updated);
        return new ServiceDetail(toCard(updated, analysis), updated.attrs(), updated.tags(),
                updated.version());
    }

    // ------------------------------------------------------------------

    private CiDetail requireService(UUID serviceId) {
        CiDetail detail = ciQueryService.get(serviceId);
        if (!SERVICE_TYPE.equals(detail.typeCode())) {
            throw new CmdbException(ErrorCode.NOT_FOUND, "Service not found: " + serviceId);
        }
        return detail;
    }

    private ServiceCard card(CiSummary summary) {
        CiDetail detail = ciQueryService.get(summary.id());
        return toCard(detail, analyze(detail));
    }

    private ServiceCard toCard(CiDetail service, Analysis analysis) {
        return new ServiceCard(service.id(), code(service), service.name(), service.status(),
                service.env(), owner(service), slaLevel(service), systemName(analysis),
                analysis.score.value(), analysis.score.gaps(), analysis.resources.size(),
                analysis.dependencies.size());
    }

    private Analysis analyze(CiDetail service) {
        Analysis analysis = new Analysis();
        Map<UUID, CiDetail> cache = new HashMap<>();
        Map<Long, String> typeCodes = new LinkedHashMap<>();
        cache.put(service.id(), service);
        Set<UUID> visited = new HashSet<>();
        visited.add(service.id());

        // Ancestors: walk incoming CONTAINS up to a small depth.
        Deque<UUID> frontier = new ArrayDeque<>();
        frontier.add(service.id());
        for (int depth = 0; depth < 5 && !frontier.isEmpty(); depth++) {
            int levelSize = frontier.size();
            for (int i = 0; i < levelSize; i++) {
                UUID current = frontier.poll();
                for (Relation relation : relationService.activeByCi(current, false)) {
                    if (!CONTAINS.equals(typeCode(relation, typeCodes))) {
                        continue;
                    }
                    CiDetail parent = lookup(relation.srcId(), cache);
                    if (parent == null || !visited.add(parent.id())) {
                        continue;
                    }
                    addToLayer(analysis, parent, CONTAINS);
                    if (HIERARCHY_TYPES.contains(parent.typeCode())) {
                        frontier.add(parent.id());
                    }
                }
            }
        }

        for (Relation relation : relationService.activeByCi(service.id(), true)) {
            CiDetail target = lookup(relation.dstId(), cache);
            if (target == null) {
                continue;
            }
            String relationType = typeCode(relation, typeCodes);
            if (CONTAINS.equals(relationType)) {
                if (HIERARCHY_TYPES.contains(target.typeCode())) {
                    addToLayer(analysis, target, CONTAINS);
                }
                continue;
            }
            if (DEPENDS_ON.equals(relationType) && SERVICE_TYPE.equals(target.typeCode())) {
                analysis.dependencies.add(node(target, relationType));
                analysis.declaredDependencies++;
            } else if (SERVICE_TYPE.equals(target.typeCode())) {
                analysis.dependencies.add(node(target, relationType));
            } else {
                if (DEPENDS_ON.equals(relationType)) {
                    analysis.declaredDependencies++;
                }
                analysis.resources.add(node(target, relationType));
            }
        }

        for (Relation relation : relationService.activeByCi(service.id(), false)) {
            if (!DEPENDS_ON.equals(typeCode(relation, typeCodes))) {
                continue;
            }
            CiDetail caller = lookup(relation.srcId(), cache);
            if (caller != null && SERVICE_TYPE.equals(caller.typeCode())) {
                analysis.callers.add(node(caller, DEPENDS_ON));
            }
        }

        int runtime = (int) analysis.resources.stream()
                .filter(node -> RUNS_ON.equals(node.relationType())).count();
        boolean offline = analysis.resources.stream()
                .anyMatch(node -> OFFLINE_STATUSES.contains(node.status()));
        CompletenessCalculator.Facts facts = new CompletenessCalculator.Facts(code(service),
                owner(service), slaLevel(service), !analysis.systems.isEmpty(),
                !analysis.lines.isEmpty(), !analysis.applications.isEmpty(), runtime,
                analysis.declaredDependencies, offline);
        analysis.score = CompletenessCalculator.evaluate(facts);
        return analysis;
    }

    private void addToLayer(Analysis analysis, CiDetail ci, String relationType) {
        BlueprintNode node = node(ci, relationType);
        switch (ci.typeCode()) {
            case "business_line" -> analysis.lines.add(node);
            case "system" -> analysis.systems.add(node);
            case "module" -> analysis.modules.add(node);
            case "application" -> analysis.applications.add(node);
            default -> {
            }
        }
    }

    private CiDetail lookup(UUID ciId, Map<UUID, CiDetail> cache) {
        if (cache.containsKey(ciId)) {
            return cache.get(ciId);
        }
        try {
            CiDetail detail = ciQueryService.get(ciId);
            cache.put(ciId, detail);
            return detail;
        } catch (CmdbException e) {
            if (ErrorCode.NOT_FOUND.code().equals(e.code())) {
                cache.put(ciId, null);
                return null;
            }
            throw e;
        }
    }

    private String typeCode(Relation relation, Map<Long, String> cache) {
        return cache.computeIfAbsent(relation.typeId(), relationService::typeCodeOf);
    }

    private static BlueprintNode node(CiDetail ci, String relationType) {
        return new BlueprintNode(ci.id(), ci.typeCode(), ci.name(), ci.status(), ci.env(),
                relationType);
    }

    private static String code(CiDetail service) {
        Object code = service.attrs().get("service_code");
        if (code != null && !code.toString().isBlank()) {
            return code.toString();
        }
        return service.uniqueKey();
    }

    private static String owner(CiDetail service) {
        Object owner = service.attrs().get("owner");
        if (owner != null && !owner.toString().isBlank()) {
            return owner.toString();
        }
        return service.ownerId() == null ? null : "user:" + service.ownerId();
    }

    private static String slaLevel(CiDetail service) {
        Object sla = service.attrs().get("sla_level");
        return sla == null || sla.toString().isBlank() ? null : sla.toString();
    }

    private static String systemName(Analysis analysis) {
        return analysis.systems.isEmpty() ? null : analysis.systems.get(0).name();
    }

    /** Mutable accumulator of one blueprint traversal. */
    private static final class Analysis {
        private final List<BlueprintNode> lines = new ArrayList<>();
        private final List<BlueprintNode> systems = new ArrayList<>();
        private final List<BlueprintNode> modules = new ArrayList<>();
        private final List<BlueprintNode> applications = new ArrayList<>();
        private final List<BlueprintNode> resources = new ArrayList<>();
        private final List<BlueprintNode> dependencies = new ArrayList<>();
        private final List<BlueprintNode> callers = new ArrayList<>();
        private int declaredDependencies;
        private CompletenessCalculator.Score score = new CompletenessCalculator.Score(0, List.of());
    }
}
