package com.acme.cmdb.core;

import com.acme.cmdb.model.app.AttrDefCmd;
import com.acme.cmdb.model.app.CreateTypeCmd;
import com.acme.cmdb.model.app.ModelService;
import com.acme.cmdb.model.domain.CiType;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.List;

/**
 * Test fixtures of the write-service tests: one dedicated CI type
 * ({@code t3_host}) and a hard reset between tests.
 *
 * <p>The type carries a {@code cloud_api}-authoritative attribute
 * ({@code instance_id}/{@code spec}), a {@code manual}-authoritative attribute
 * ({@code owner_id}, used for locks and conflicts) and an enum
 * ({@code status}). The seeded {@code cloud_host} type has no
 * {@code manual}-authority attribute, which is why the tests declare their own
 * type instead of reusing the V2 seed.</p>
 */
public class CoreFixtures {

    public static final String TYPE_CODE = "t3_host";
    public static final String HOST_REF = "huawei:1:cn-north-4:ecs:i-1";

    private final JdbcTemplate jdbc;
    private final ModelService modelService;

    public CoreFixtures(JdbcTemplate jdbc, ModelService modelService) {
        this.jdbc = jdbc;
        this.modelService = modelService;
    }

    /** Removes every CI and the test type so each test starts from an empty slate. */
    public void reset() {
        String ciOfTestType = "SELECT id FROM ci WHERE type_id IN "
                + "(SELECT id FROM ci_type WHERE code = '" + TYPE_CODE + "')";
        jdbc.execute("DELETE FROM outbox_event WHERE aggregate_id IN "
                + "(SELECT id::text FROM ci WHERE type_id IN "
                + "(SELECT id FROM ci_type WHERE code = '" + TYPE_CODE + "'))");
        jdbc.execute("DELETE FROM reconcile_conflict WHERE ci_id IN (" + ciOfTestType + ")");
        jdbc.execute("DELETE FROM ci_attr_version WHERE ci_id IN (" + ciOfTestType + ")");
        jdbc.execute("DELETE FROM ci_history WHERE ci_id IN (" + ciOfTestType + ")");
        jdbc.execute("DELETE FROM ci_tag WHERE ci_id IN (" + ciOfTestType + ")");
        jdbc.execute("DELETE FROM ci_lock WHERE ci_id IN (" + ciOfTestType + ")");
        jdbc.execute("DELETE FROM ci WHERE type_id IN "
                + "(SELECT id FROM ci_type WHERE code = '" + TYPE_CODE + "')");
        jdbc.execute("DELETE FROM ci_type WHERE code = '" + TYPE_CODE + "'");
    }

    public CiType ensureHostType() {
        return modelService.createType(new CreateTypeCmd(TYPE_CODE, "Task 3 host", null, null, null,
                List.of(
                        new AttrDefCmd("instance_id", "实例 ID", "string", true, List.of(), null,
                                null, false, "cloud_api", true, 10, null),
                        new AttrDefCmd("spec", "规格", "string", false, List.of(), null,
                                null, false, "cloud_api", false, 20, null),
                        new AttrDefCmd("status", "状态", "enum", false,
                                List.of("running", "stopped", "error"), null, null, false,
                                "cloud_api", true, 30, null),
                        AttrDefCmd.optionalString("owner_id", "负责人"))));
    }

    public long hostTypeId() {
        Long id = jdbc.queryForObject("SELECT id FROM ci_type WHERE code = ?", Long.class,
                TYPE_CODE);
        if (id == null) {
            throw new IllegalStateException("test CI type " + TYPE_CODE + " does not exist");
        }
        return id;
    }
}