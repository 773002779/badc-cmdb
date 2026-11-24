package com.acme.cmdb;

import com.acme.cmdb.core.app.CiWriteCommand;
import com.acme.cmdb.core.app.CiWriteResult;
import com.acme.cmdb.core.app.CiWriteService;
import com.acme.cmdb.model.app.AttrDefCmd;
import com.acme.cmdb.model.app.CreateTypeCmd;
import com.acme.cmdb.model.app.ModelService;
import com.acme.cmdb.support.PostgresTestBase;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * End-to-end coverage of the Task 4 CI read API: cursor pagination, filters,
 * keyword search, field masking and 404 semantics.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class CiApiTest extends PostgresTestBase {

    private static final String TYPE_CODE = "api_ci_host";
    private static final String IP_ONE = "10.20.30.40";

    @Autowired
    private TestRestTemplate rest;
    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private ModelService modelService;
    @Autowired
    private CiWriteService writeService;

    private final List<UUID> created = new ArrayList<>();

    @BeforeEach
    void setUp() {
        reset();
        modelService.createType(new CreateTypeCmd(TYPE_CODE, "API 查询测试主机", null, null, null,
                List.of(
                        new AttrDefCmd("instance_id", "实例 ID", "string", true, List.of(), null,
                                null, false, "cloud_api", true, 10, null),
                        new AttrDefCmd("private_ip", "私网 IP", "string", false, List.of(), null,
                                null, false, "cloud_api", true, 20, null),
                        new AttrDefCmd("secret", "敏感字段", "string", false, List.of(), null,
                                null, true, "manual", false, 30, null),
                        new AttrDefCmd("installed_at", "安装时间", "datetime", false, List.of(),
                                null, null, false, "agent", false, 40, null))));

        created.clear();
        for (int i = 0; i < 25; i++) {
            Map<String, Object> attrs = new LinkedHashMap<>();
            attrs.put("instance_id", "i-" + i);
            attrs.put("private_ip", i == 0 ? IP_ONE : "10.20.30." + (100 + i));
            attrs.put("secret", "secret-" + i);
            attrs.put("installed_at", "2026-10-19T13:20:00Z");
            Map<String, String> tags = new LinkedHashMap<>();
            tags.put("system", i < 5 ? "aaa" : "bbb");
            tags.put("env", "prod");
            CiWriteResult result = writeService.write(new CiWriteCommand(
                    "manual", TYPE_CODE, "manual:apitest:host-" + i, "host-" + i,
                    attrs, tags, "tester", List.of(), null, null, "prod", 1000L + i, null, null));
            created.add(result.ciId());
        }
    }

    @Test
    void cursor_pagination_has_no_duplicates_and_visits_every_ci() {
        Set<UUID> ids = new HashSet<>();
        String cursor = null;
        int pages = 0;

        while (true) {
            ResponseEntity<Map> response = rest.getForEntity(
                    "/api/v1/cis?type=" + TYPE_CODE + "&page_size=10"
                            + (cursor == null ? "" : "&cursor=" + cursor), Map.class);
            assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
            Map<String, Object> body = body(response);
            List<Map<String, Object>> items = items(body);
            pages++;
            for (Map<String, Object> item : items) {
                assertThat(ids.add(UUID.fromString((String) item.get("id"))))
                        .as("duplicate CI across pages")
                        .isTrue();
            }
            boolean hasMore = (Boolean) body.get("has_more");
            cursor = (String) body.get("next_cursor");
            assertThat(hasMore).isEqualTo(cursor != null);
            if (!hasMore) {
                break;
            }
        }

        assertThat(pages).isEqualTo(3);
        assertThat(ids).containsExactlyInAnyOrderElementsOf(created);
    }

    @Test
    void filters_by_type_tag_and_ip() {
        ResponseEntity<Map> byTags = rest.getForEntity(
                "/api/v1/cis?type=" + TYPE_CODE + "&tag=system:aaa&tag=env:prod&page_size=50",
                Map.class);
        assertThat(items(body(byTags))).hasSize(5);

        ResponseEntity<Map> byIp = rest.getForEntity(
                "/api/v1/cis?type=" + TYPE_CODE + "&ip=" + IP_ONE, Map.class);
        List<Map<String, Object>> items = items(body(byIp));
        assertThat(items).singleElement().satisfies(item ->
                assertThat(item).containsEntry("name", "host-0"));
    }

    @Test
    void detail_masks_sensitive_attributes_by_default() {
        ResponseEntity<Map> response = rest.getForEntity(
                "/api/v1/cis/" + created.get(0), Map.class);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        Map<String, Object> body = body(response);
        assertThat(body).containsEntry("type", TYPE_CODE).containsEntry("name", "host-0");
        @SuppressWarnings("unchecked")
        Map<String, Object> attrs = (Map<String, Object>) body.get("attrs");
        assertThat(attrs).containsEntry("instance_id", "i-0").doesNotContainKey("secret");
        assertThat((List<String>) body.get("masked")).contains("secret");
    }

    @Test
    void list_masks_sensitive_attributes_too() {
        ResponseEntity<Map> response = rest.getForEntity(
                "/api/v1/cis?type=" + TYPE_CODE + "&name_like=host-0&page_size=1", Map.class);
        Map<String, Object> item = items(body(response)).get(0);

        @SuppressWarnings("unchecked")
        Map<String, Object> attrs = (Map<String, Object>) item.get("attrs");
        assertThat(attrs).doesNotContainKey("secret");
        assertThat((List<String>) item.get("masked")).contains("secret");
    }

    @Test
    void keyword_search_matches_name_and_attribute_values() {
        ResponseEntity<Map> byName = rest.getForEntity("/api/v1/cis/search?q=host-7", Map.class);
        assertThat(items(body(byName))).singleElement()
                .satisfies(item -> assertThat(item).containsEntry("name", "host-7"));

        ResponseEntity<Map> byIp = rest.getForEntity("/api/v1/cis/search?q=" + IP_ONE, Map.class);
        assertThat(items(body(byIp))).singleElement()
                .satisfies(item -> assertThat(item).containsEntry("name", "host-0"));
    }

    @Test
    void unknown_ci_returns_404_and_bad_inputs_return_400() {
        ResponseEntity<Map> missing = rest.getForEntity("/api/v1/cis/" + UUID.randomUUID(), Map.class);
        assertThat(missing.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(body(missing)).containsEntry("code", "CMDB-4040");

        ResponseEntity<Map> badCursor = rest.getForEntity(
                "/api/v1/cis?type=" + TYPE_CODE + "&cursor=not-a-cursor", Map.class);
        assertThat(badCursor.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(body(badCursor)).containsEntry("code", "CMDB-4001");

        ResponseEntity<Map> badSize = rest.getForEntity(
                "/api/v1/cis?type=" + TYPE_CODE + "&page_size=500", Map.class);
        assertThat(badSize.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);

        ResponseEntity<Map> unknownType = rest.getForEntity(
                "/api/v1/cis?type=no_such_type", Map.class);
        assertThat(unknownType.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(body(unknownType)).containsEntry("code", "CMDB-4040");
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> body(ResponseEntity<Map> response) {
        return response.getBody();
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> items(Map<String, Object> body) {
        return (List<Map<String, Object>>) body.get("items");
    }

    private void reset() {
        String ciIds = "SELECT id FROM ci WHERE type_id IN "
                + "(SELECT id FROM ci_type WHERE code = '" + TYPE_CODE + "')";
        jdbc.execute("DELETE FROM outbox_event WHERE aggregate_id IN "
                + "(SELECT id::text FROM ci WHERE type_id IN "
                + "(SELECT id FROM ci_type WHERE code = '" + TYPE_CODE + "'))");
        jdbc.execute("DELETE FROM reconcile_conflict WHERE ci_id IN (" + ciIds + ")");
        jdbc.execute("DELETE FROM ci_attr_version WHERE ci_id IN (" + ciIds + ")");
        jdbc.execute("DELETE FROM ci_history WHERE ci_id IN (" + ciIds + ")");
        jdbc.execute("DELETE FROM ci_tag WHERE ci_id IN (" + ciIds + ")");
        jdbc.execute("DELETE FROM ci_lock WHERE ci_id IN (" + ciIds + ")");
        jdbc.execute("DELETE FROM ci WHERE type_id IN "
                + "(SELECT id FROM ci_type WHERE code = '" + TYPE_CODE + "')");
        jdbc.execute("DELETE FROM ci_type WHERE code = '" + TYPE_CODE + "'");
    }
}