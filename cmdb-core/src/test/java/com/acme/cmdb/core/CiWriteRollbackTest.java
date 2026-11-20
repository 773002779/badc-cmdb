package com.acme.cmdb.core;

import com.acme.cmdb.core.app.CiWriteCommand;
import com.acme.cmdb.core.app.CiWriteService;
import com.acme.cmdb.core.domain.OutboxEvent;
import com.acme.cmdb.core.infra.CiAttrVersionMapper;
import com.acme.cmdb.core.infra.CiHistoryMapper;
import com.acme.cmdb.core.infra.CiLockMapper;
import com.acme.cmdb.core.infra.CiMapper;
import com.acme.cmdb.core.infra.CiTagMapper;
import com.acme.cmdb.core.infra.OutboxMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.context.junit.jupiter.SpringExtension;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Proves that a failure in a downstream insert rolls the whole CI write back:
 * the CI, its attribute history, tags and change history must not survive.
 */
@ExtendWith(SpringExtension.class)
@ContextConfiguration(classes = {CoreTestConfig.class, CiWriteRollbackTest.FailingOutboxConfig.class})
class CiWriteRollbackTest {

    @Autowired
    private CiWriteService service;
    @Autowired
    private CiMapper ciMapper;
    @Autowired
    private CiAttrVersionMapper attrVersionMapper;
    @Autowired
    private CiHistoryMapper historyMapper;
    @Autowired
    private CiTagMapper tagMapper;
    @Autowired
    private CiLockMapper lockMapper;
    @Autowired
    private CoreFixtures fixtures;
    @Autowired
    private RecordingAuditSink auditSink;
    @Autowired
    @Qualifier("failingOutboxMapper")
    private OutboxMapper outboxMapper;

    @BeforeEach
    void setUp() {
        fixtures.reset();
        fixtures.ensureHostType();
        auditSink.clear();
    }

    @Test
    void rollback_leaves_no_rows_when_outbox_insert_fails() {
        CapturingOutboxMapper failing = (CapturingOutboxMapper) outboxMapper;

        assertThatThrownBy(() -> service.write(CiWriteCommand.of("manual",
                CoreFixtures.TYPE_CODE, CoreFixtures.HOST_REF, "ecs-1",
                Map.of("instance_id", "i-rollback"), Map.of("system", "aaa"),
                "tester-manual", List.of("owner_id"))))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("simulated outbox failure");

        UUID ciId = UUID.fromString(failing.capturedAggregateId());
        assertThat(ciMapper.findById(ciId)).isEmpty();
        assertThat(attrVersionMapper.countByCi(ciId)).isZero();
        assertThat(historyMapper.countByCi(ciId)).isZero();
        assertThat(tagMapper.countByCi(ciId)).isZero();
        assertThat(lockMapper.countByCi(ciId)).isZero();
        assertThat(outboxMapper.countByAggregate(ciId.toString())).isZero();
        // No phantom audit trail for a write that rolled back (review N5).
        assertThat(auditSink.entries()).isEmpty();
    }

    @Configuration
    static class FailingOutboxConfig {

        @Bean
        @Primary
        public OutboxMapper failingOutboxMapper(NamedParameterJdbcTemplate jdbc) {
            return new CapturingOutboxMapper(jdbc);
        }
    }

    /** Inserts nothing, remembers which CI was being written, then fails. */
    static class CapturingOutboxMapper extends OutboxMapper {

        private volatile String capturedAggregateId;

        CapturingOutboxMapper(NamedParameterJdbcTemplate jdbc) {
            super(jdbc);
        }

        @Override
        public void insert(OutboxEvent event) {
            this.capturedAggregateId = event.aggregateId();
            throw new IllegalStateException("simulated outbox failure");
        }

        String capturedAggregateId() {
            return capturedAggregateId;
        }
    }
}