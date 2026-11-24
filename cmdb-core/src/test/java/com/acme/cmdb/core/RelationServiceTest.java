package com.acme.cmdb.core;

import com.acme.cmdb.common.error.CmdbException;
import com.acme.cmdb.core.app.CiWriteCommand;
import com.acme.cmdb.core.app.CiWriteResult;
import com.acme.cmdb.core.app.CiWriteService;
import com.acme.cmdb.core.app.CreateRelationCmd;
import com.acme.cmdb.core.app.RelationService;
import com.acme.cmdb.core.domain.OutboxEvent;
import com.acme.cmdb.core.domain.Relation;
import com.acme.cmdb.core.infra.OutboxMapper;
import com.acme.cmdb.core.infra.RelationHistoryMapper;
import com.acme.cmdb.core.infra.RelationMapper;
import com.acme.cmdb.model.app.CreateRelTypeCmd;
import com.acme.cmdb.model.app.ModelService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.context.junit.jupiter.SpringExtension;

import java.math.BigDecimal;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Integration tests of relation write/expire against the real PostgreSQL
 * schema (V4 included). Graph projection is covered separately in
 * {@code cmdb-graph}.
 */
@ExtendWith(SpringExtension.class)
@ContextConfiguration(classes = CoreTestConfig.class)
class RelationServiceTest {

    private static final String TYPE = CoreFixtures.TYPE_CODE;

    @Autowired
    private RelationService relations;
    @Autowired
    private CiWriteService cis;
    @Autowired
    private ModelService modelService;
    @Autowired
    private RelationMapper relationMapper;
    @Autowired
    private RelationHistoryMapper historyMapper;
    @Autowired
    private OutboxMapper outboxMapper;
    @Autowired
    private CoreFixtures fixtures;
    @Autowired
    private JdbcTemplate jdbc;

    private UUID src;
    private UUID dst;

    @BeforeEach
    void setUp() {
        fixtures.reset();
        fixtures.ensureHostType();
        jdbc.execute("DELETE FROM rel_type WHERE code = 'T5_TYPED'");
        src = ci("a");
        dst = ci("b");
    }

    @Test
    void create_writes_relation_history_and_outbox() {
        Relation relation = relations.create(new CreateRelationCmd("RUNS_ON", src, dst, "agent",
                new BigDecimal("0.80"), Map.of("port", 3306), "tester", "req-1"));

        assertThat(relation.active()).isTrue();
        assertThat(relation.confidence()).isEqualByComparingTo("0.80");
        assertThat(relation.props()).containsEntry("port", 3306);
        assertThat(relationMapper.findById(relation.id())).isPresent();

        assertThat(historyMapper.countByRelation(relation.id())).isEqualTo(1);
        List<OutboxEvent> events = outboxMapper.findByAggregate(relation.id().toString());
        assertThat(events).singleElement().satisfies(event -> {
            assertThat(event.eventType()).isEqualTo("relation.created");
            assertThat(event.aggregateType()).isEqualTo("relation");
            assertThat(event.payload()).containsEntry("type", "RUNS_ON")
                    .containsEntry("srcId", src.toString())
                    .containsEntry("dstId", dst.toString());
            @SuppressWarnings("unchecked")
            Map<String, Object> props = (Map<String, Object>) event.payload().get("props");
            assertThat(props).containsEntry("port", 3306);
        });
    }

    @Test
    void duplicate_active_relation_is_rejected() {
        relations.create(CreateRelationCmd.of("RUNS_ON", src, dst, "manual"));

        assertThatThrownBy(() -> relations.create(
                CreateRelationCmd.of("RUNS_ON", src, dst, "manual")))
                .isInstanceOf(CmdbException.class)
                .extracting("code").isEqualTo("CMDB-4091");
    }

    @Test
    void expire_is_soft_and_allows_recreation() {
        Relation relation = relations.create(CreateRelationCmd.of("RUNS_ON", src, dst, "manual"));

        Relation expired = relations.expire(relation.id(), "tester", "req-expire");

        assertThat(expired.active()).isFalse();
        assertThat(expired.validTo()).isNotNull();
        assertThat(relationMapper.findActive(relation.typeId(), src, dst)).isEmpty();
        assertThat(historyMapper.countByRelation(relation.id())).isEqualTo(2);
        assertThat(outboxMapper.findByAggregate(relation.id().toString()))
                .extracting(OutboxEvent::eventType)
                .containsExactly("relation.created", "relation.expired");
        assertThatThrownBy(() -> relations.expire(relation.id(), "tester", null))
                .isInstanceOf(CmdbException.class)
                .extracting("code").isEqualTo("CMDB-4090");

        Relation recreated = relations.create(CreateRelationCmd.of("RUNS_ON", src, dst, "manual"));
        assertThat(recreated.id()).isNotEqualTo(relation.id());
        assertThat(relationMapper.findActive(recreated.typeId(), src, dst)).isPresent();
    }

    @Test
    void endpoint_and_input_validation() {
        assertThatThrownBy(() -> relations.create(
                CreateRelationCmd.of("RUNS_ON", src, UUID.randomUUID(), "manual")))
                .isInstanceOf(CmdbException.class)
                .extracting("code").isEqualTo("CMDB-4040");

        assertThatThrownBy(() -> relations.create(
                CreateRelationCmd.of("NO_SUCH_REL", src, dst, "manual")))
                .isInstanceOf(CmdbException.class)
                .extracting("code").isEqualTo("CMDB-4040");

        assertThatThrownBy(() -> relations.create(new CreateRelationCmd("RUNS_ON", src, dst,
                "bogus", null, Map.of(), null, null)))
                .isInstanceOf(CmdbException.class)
                .extracting("code").isEqualTo("CMDB-4001");

        assertThatThrownBy(() -> relations.create(new CreateRelationCmd("RUNS_ON", src, dst,
                "manual", new BigDecimal("1.5"), Map.of(), null, null)))
                .isInstanceOf(CmdbException.class)
                .extracting("code").isEqualTo("CMDB-4001");
    }

    @Test
    void relation_type_constraints_are_enforced() {
        modelService.createRelType(new CreateRelTypeCmd("T5_TYPED", "typed", "k8s_pod",
                "k8s_pod", null, null, null, null, null));

        assertThatThrownBy(() -> relations.create(
                CreateRelationCmd.of("T5_TYPED", src, dst, "manual")))
                .isInstanceOf(CmdbException.class)
                .extracting("code").isEqualTo("CMDB-4220");
    }

    private UUID ci(String suffix) {
        CiWriteResult result = cis.write(CiWriteCommand.of("manual", TYPE,
                "manual:t5:" + suffix, "host-" + suffix, attrs("instance_id", "i-" + suffix)));
        return result.ciId();
    }

    private static Map<String, Object> attrs(Object... keyValues) {
        Map<String, Object> attrs = new LinkedHashMap<>();
        for (int i = 0; i < keyValues.length; i += 2) {
            attrs.put((String) keyValues[i], keyValues[i + 1]);
        }
        return attrs;
    }
}