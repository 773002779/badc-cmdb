package com.acme.cmdb.graph;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.neo4j.driver.Driver;
import org.neo4j.driver.Record;
import org.neo4j.driver.Result;
import org.neo4j.driver.Session;
import org.neo4j.driver.exceptions.Neo4jException;
import org.neo4j.driver.types.Node;
import org.neo4j.driver.types.Path;
import org.neo4j.driver.types.Relationship;
import org.springframework.stereotype.Repository;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * Neo4j implementation of {@link GraphRepository}.
 *
 * <p>Nodes are {@code (:CI {id})}; relationship types are the configured codes
 * ({@code RUNS_ON}, {@code CONNECTS_TO}, ...). Neo4j cannot parameterize a
 * relationship type, so the code is validated against
 * {@code ^[A-Za-z][A-Za-z0-9_]*$} before interpolation. Node merges carry a
 * {@code version} guard so a delayed old event can never overwrite a newer
 * projection. Relationship props are stored as JSON text because Neo4j only
 * accepts flat property values.</p>
 */
@Repository
public class Neo4jGraphRepository implements GraphRepository {

    private static final Pattern TYPE_PATTERN = Pattern.compile("^[A-Za-z][A-Za-z0-9_]*$");
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final TypeReference<Map<String, Object>> MAP = new TypeReference<>() {
    };

    private static final String MERGE_CI = """
            MERGE (n:CI {id: $id})
            WITH n
            WHERE n.version IS NULL OR n.version <= $version
            SET n.type = $type,
                n.name = $name,
                n.status = $status,
                n.env = $env,
                n.updated_at = $updatedAt,
                n.version = $version,
                n.deleted = false
            """;

    private final Driver driver;

    public Neo4jGraphRepository(Driver driver) {
        this.driver = driver;
    }

    @Override
    public void mergeCi(GraphNode node) {
        Map<String, Object> params = new LinkedHashMap<>();
        params.put("id", node.id().toString());
        params.put("type", node.type());
        params.put("name", node.name());
        params.put("status", node.status());
        params.put("env", node.env());
        params.put("updatedAt", node.updatedAt() == null ? null : node.updatedAt().toString());
        params.put("version", node.version());
        runWrite(MERGE_CI, params);
    }

    @Override
    public void deleteCi(UUID id) {
        runWrite("MATCH (n:CI {id: $id}) SET n.deleted = true", Map.of("id", id.toString()));
    }

    @Override
    public void mergeRelation(GraphEdge edge) {
        String type = requireType(edge.type());
        String cypher = "MATCH (s:CI {id: $src}), (d:CI {id: $dst}) "
                + "MERGE (s)-[r:" + type + " {relationId: $relationId}]->(d) "
                + "SET r.type = $type, r.source = $source, r.confidence = $confidence, "
                + "r.valid_from = $validFrom, r.props_json = $propsJson";
        Map<String, Object> params = new LinkedHashMap<>();
        params.put("src", edge.srcId().toString());
        params.put("dst", edge.dstId().toString());
        params.put("relationId", edge.relationId().toString());
        params.put("type", type);
        params.put("source", edge.source());
        params.put("confidence", edge.confidence() == null
                ? 1.0d : edge.confidence().doubleValue());
        params.put("validFrom", edge.validFrom() == null ? null : edge.validFrom().toString());
        params.put("propsJson", writeJson(edge.props()));
        runWrite(cypher, params);
    }

    @Override
    public void deleteRelation(UUID relationId) {
        runWrite("MATCH ()-[r {relationId: $relationId}]->() DELETE r",
                Map.of("relationId", relationId.toString()));
    }

    @Override
    public void clear() {
        runWrite("MATCH (n) DETACH DELETE n", Map.of());
    }

    @Override
    public boolean isDegraded() {
        try {
            driver.verifyConnectivity();
            return false;
        } catch (RuntimeException e) {
            return true;
        }
    }

    @Override
    public TopologyView topology(TopologyQuery query) {
        if (query.depth() < 1 || query.depth() > 3) {
            throw new IllegalArgumentException("depth must be within [1, 3]: " + query.depth());
        }
        if (query.limit() < 1 || query.limit() > TopologyQuery.MAX_LIMIT) {
            throw new IllegalArgumentException(
                    "limit must be within [1, " + TopologyQuery.MAX_LIMIT + "]: " + query.limit());
        }
        String pattern = switch (query.direction()) {
            case "out" -> "(a)-[r]->(b)";
            case "in" -> "(a)<-[r]-(b)";
            case "both" -> "(a)-[r]-(b)";
            default -> throw new IllegalArgumentException(
                    "direction must be in/out/both: " + query.direction());
        };
        String cypher = "MATCH (a:CI) WHERE a.id IN $ids "
                + "MATCH " + pattern + " "
                + "WHERE size($relTypes) = 0 OR type(r) IN $relTypes "
                + "RETURN startNode(r).id AS src, endNode(r).id AS dst, type(r) AS type, "
                + "r.relationId AS relationId, "
                + "r.source AS source, r.confidence AS confidence, "
                + "r.props_json AS propsJson, r.valid_from AS validFrom "
                + "LIMIT $edgeLimit";
        int edgeBudget = query.limit() * 4 + 1;

        try (Session session = driver.session()) {
            // Iterative breadth-first expansion instead of one variable-length
            // MATCH. Enumerating every path to depth 3 explodes on a dense graph;
            // expanding one frontier per round keeps the cost proportional to the
            // returned edge budget and makes the P95 target achievable at 1M edges.
            Set<UUID> visited = new LinkedHashSet<>();
            visited.add(query.rootId());
            List<UUID> frontier = List.of(query.rootId());
            Map<String, GraphEdge> edges = new LinkedHashMap<>();
            boolean truncated = false;

            for (int depth = 1; depth <= query.depth() && !frontier.isEmpty(); depth++) {
                int remaining = edgeBudget - edges.size();
                if (remaining <= 0) {
                    truncated = true;
                    break;
                }
                Map<String, Object> params = new LinkedHashMap<>();
                params.put("ids", frontier.stream().map(UUID::toString).toList());
                params.put("relTypes", List.copyOf(query.relTypes()));
                params.put("edgeLimit", remaining);
                List<Record> records = session.executeRead(tx ->
                        tx.run(cypher, params).list());
                if (records.size() >= remaining) {
                    truncated = true;
                }

                List<UUID> next = new ArrayList<>();
                for (Record record : records) {
                    UUID src = uuid(record.get("src"));
                    UUID dst = uuid(record.get("dst"));
                    UUID relationId = uuid(record.get("relationId"));
                    GraphEdge edge = new GraphEdge(relationId,
                            record.get("type").asString(null), src, dst,
                            record.get("source").asString(null),
                            decimal(record.get("confidence")),
                            readProps(record.get("propsJson").asString(null)),
                            instant(record.get("validFrom").asString(null)));
                    edges.putIfAbsent(edgeKey(edge), edge);
                    for (UUID node : List.of(src, dst)) {
                        if (visited.contains(node)) {
                            continue;
                        }
                        if (visited.size() >= query.limit()) {
                            truncated = true;
                            break;
                        }
                        visited.add(node);
                        next.add(node);
                    }
                    if (truncated) {
                        break;
                    }
                }
                frontier = next;
                if (truncated) {
                    break;
                }
            }

            List<GraphEdge> visibleEdges = edges.values().stream()
                    .filter(edge -> visited.contains(edge.srcId())
                            && visited.contains(edge.dstId()))
                    .toList();
            List<GraphNode> nodes = loadNodes(session, new ArrayList<>(visited));
            return new TopologyView(nodes, visibleEdges, truncated, false);
        } catch (Neo4jException | IllegalStateException e) {
            throw new GraphUnavailableException("Neo4j topology query failed", e);
        }
    }

    private static String edgeKey(GraphEdge edge) {
        return edge.relationId() != null ? edge.relationId().toString()
                : edge.srcId() + "|" + edge.dstId() + "|" + edge.type();
    }

    @Override
    public List<PathView> paths(UUID from, UUID to, int maxDepth) {
        if (maxDepth < 1 || maxDepth > 10) {
            throw new IllegalArgumentException("maxDepth must be within [1, 10]: " + maxDepth);
        }
        String cypher = "MATCH p=(a:CI {id: $from})-[*1.." + maxDepth + "]-(b:CI {id: $to}) "
                + "RETURN p LIMIT 10";
        try (Session session = driver.session()) {
            return session.executeRead(tx -> {
                List<PathView> paths = new ArrayList<>();
                for (Record record : tx.run(cypher,
                        Map.of("from", from.toString(), "to", to.toString())).list()) {
                    Path path = record.get("p").asPath();
                    List<UUID> nodeIds = new ArrayList<>();
                    for (Node node : path.nodes()) {
                        nodeIds.add(UUID.fromString(node.get("id").asString()));
                    }
                    List<String> edgeTypes = new ArrayList<>();
                    for (Relationship relationship : path.relationships()) {
                        edgeTypes.add(relationship.type());
                    }
                    paths.add(new PathView(nodeIds, edgeTypes));
                }
                return paths;
            });
        } catch (Neo4jException | IllegalStateException e) {
            throw new GraphUnavailableException("Neo4j path query failed", e);
        }
    }

    @Override
    public int countNodes() {
        return count("MATCH (n:CI) RETURN count(n) AS c");
    }

    @Override
    public int countEdges() {
        return count("MATCH ()-[r]->() RETURN count(r) AS c");
    }

    // ------------------------------------------------------------------
    // Helpers
    // ------------------------------------------------------------------

    private void runWrite(String cypher, Map<String, Object> params) {
        try (Session session = driver.session()) {
            session.executeWrite(tx -> tx.run(cypher, params).consume());
        } catch (Neo4jException | IllegalStateException e) {
            throw new GraphUnavailableException("Neo4j write failed", e);
        }
    }

    private int count(String cypher) {
        try (Session session = driver.session()) {
            return session.executeRead(tx -> tx.run(cypher).single().get("c").asInt());
        } catch (Neo4jException | IllegalStateException e) {
            throw new GraphUnavailableException("Neo4j count failed", e);
        }
    }

    private static List<GraphNode> loadNodes(Session session, List<UUID> ids) {
        if (ids.isEmpty()) {
            return List.of();
        }
        List<String> stringIds = ids.stream().map(UUID::toString).toList();
        List<Record> records = session.executeRead(tx -> tx.run("""
                        MATCH (n:CI) WHERE n.id IN $ids
                        RETURN n.id AS id, n.type AS type, n.name AS name, n.status AS status,
                               n.env AS env, n.updated_at AS updatedAt, n.version AS version
                        """, Map.of("ids", stringIds)).list());
        Map<UUID, GraphNode> byId = new LinkedHashMap<>();
        for (Record record : records) {
            UUID id = uuid(record.get("id"));
            byId.put(id, new GraphNode(id,
                    record.get("type").asString(null),
                    record.get("name").asString(null),
                    record.get("status").asString(null),
                    record.get("env").asString(null),
                    instant(record.get("updatedAt").asString(null)),
                    record.get("version").isNull() ? 1L : record.get("version").asLong()));
        }
        List<GraphNode> nodes = new ArrayList<>();
        for (UUID id : ids) {
            GraphNode node = byId.get(id);
            if (node != null) {
                nodes.add(node);
            }
        }
        return nodes;
    }

    private static String requireType(String type) {
        if (type == null || !TYPE_PATTERN.matcher(type).matches()) {
            throw new IllegalArgumentException("Invalid relation type: " + type);
        }
        return type;
    }

    private static UUID uuid(org.neo4j.driver.Value value) {
        String raw = value.asString(null);
        return raw == null ? null : UUID.fromString(raw);
    }

    private static BigDecimal decimal(org.neo4j.driver.Value value) {
        return value == null || value.isNull() ? null : BigDecimal.valueOf(value.asDouble());
    }

    private static Instant instant(String value) {
        return value == null || value.isBlank() ? null : Instant.parse(value);
    }

    private static String writeJson(Map<String, Object> props) {
        try {
            return JSON.writeValueAsString(props == null ? Map.of() : props);
        } catch (JsonProcessingException e) {
            throw new IllegalArgumentException("Relation props are not serializable", e);
        }
    }

    private static Map<String, Object> readProps(String json) {
        if (json == null || json.isBlank()) {
            return Map.of();
        }
        try {
            return JSON.readValue(json, MAP);
        } catch (JsonProcessingException e) {
            return Map.of();
        }
    }
}