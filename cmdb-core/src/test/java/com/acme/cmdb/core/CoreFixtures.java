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
 * <p>Attributes: {@code instance_id}/{@code spec}/{@code zone} are
 * {@code cloud_api}-authoritative, {@code conf_owner} is
 * {@code manual}-authoritative (used for the authority/conflict tests) and
 * {@code installed_at} is a {@code datetime} attribute (review I2). The core
 * columns {@code status/env/owner_id/org_unit_id} are set through the command,
 * not through attributes (review round 1).</p>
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
        jdbc.execute("DELETE FROM relation_history WHERE relation_id IN (SELECT id FROM relation "
                + "WHERE src_id IN (" + ciOfTestType + ") OR dst_id IN (" + ciOfTestType + "))");
        jdbc.execute("DELETE FROM relation WHERE src_id IN (" + ciOfTestType + ") "
                + "OR dst_id IN (" + ciOfTestType + ")");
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
                        new AttrDefCmd("zone", "可用区", "string", false, List.of(), null,
                                null, false, "cloud_api", false, 30, null),
                        AttrDefCmd.optionalString("conf_owner", "冲突测试负责人"),
                        new AttrDefCmd("installed_at", "安装时间", "datetime", false, List.of(), null,
                                null, false, "agent", false, 40, null))));
    }
}