package com.acme.cmdb.core;

import com.acme.cmdb.common.audit.AuditSink;
import com.acme.cmdb.core.app.AuthorityResolver;
import com.acme.cmdb.core.app.CiWriteCommand;
import com.acme.cmdb.core.app.CiWriteResult;
import com.acme.cmdb.core.app.CiWriteService;
import com.acme.cmdb.core.app.UniqueKeyBuilder;
import com.acme.cmdb.core.domain.Ci;
import com.acme.cmdb.core.infra.CiAttrVersionMapper;
import com.acme.cmdb.core.infra.CiHistoryMapper;
import com.acme.cmdb.core.infra.CiLockMapper;
import com.acme.cmdb.core.infra.CiMapper;
import com.acme.cmdb.core.infra.CiTagMapper;
import com.acme.cmdb.core.infra.OutboxMapper;
import com.acme.cmdb.core.infra.ReconcileConflictMapper;
import com.acme.cmdb.model.app.ModelService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.context.junit.jupiter.SpringExtension;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Review N5: audit delivery must be robust and must never survive a rollback.
 * <ul>
 *   <li>a second {@link AuditSink} bean must not fail bean resolution or the
 *       write;</li>
 *   <li>a throwing sink is logged and swallowed, the data write still commits;</li>
 *   <li>audit entries are delivered after commit, so an outer rollback leaves no
 *       audit trail.</li>
 * </ul>
 */
@ExtendWith(SpringExtension.class)
@ContextConfiguration(classes = {CoreTestConfig.class, CiWriteAuditTest.TwoSinksConfig.class})
class CiWriteAuditTest {

    private static final String TYPE = CoreFixtures.TYPE_CODE;
    private static final String KEY = CoreFixtures.HOST_REF;

    @Autowired
    private CiWriteService service;
    @Autowired
    private ModelService modelService;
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
    private ReconcileConflictMapper conflictMapper;
    @Autowired
    private OutboxMapper outboxMapper;
    @Autowired
    private CoreFixtures fixtures;
    @Autowired
    private PlatformTransactionManager transactionManager;
    @Autowired
    @org.springframework.beans.factory.annotation.Qualifier("recordingAuditSink")
    private RecordingAuditSink recordingAuditSink;
    @Autowired
    @org.springframework.beans.factory.annotation.Qualifier("extraAuditSink")
    private RecordingAuditSink extraAuditSink;

    @BeforeEach
    void setUp() {
        fixtures.reset();
        fixtures.ensureHostType();
        recordingAuditSink.clear();
        extraAuditSink.clear();
    }

    @Test
    void audit_fans_out_to_every_sink_even_with_duplicate_beans() {
        CiWriteResult created = service.write(lockWrite());

        assertThat(created.created()).isTrue();
        assertThat(lockMapper.findAttrCodes(created.ciId())).containsExactly("owner_id");
        // Review NB3: every registered sink receives the entry (fan-out, no silent drop).
        assertThat(recordingAuditSink.byAction("ci.lock")).hasSize(1);
        assertThat(extraAuditSink.byAction("ci.lock")).hasSize(1);
        assertThat(extraAuditSink.byAction("ci.lock").get(0))
                .isEqualTo(recordingAuditSink.byAction("ci.lock").get(0));
    }

    @Test
    void throwing_audit_sink_does_not_fail_the_write() {
        CiWriteService noisy = serviceWith(AuditProviders.of(new AuditProviders.ThrowingAuditSink()));
        TransactionTemplate transaction = new TransactionTemplate(transactionManager);

        CiWriteResult created = transaction.execute(status -> noisy.write(lockWrite()));

        assertThat(created).isNotNull();
        assertThat(created.created()).isTrue();
        assertThat(ciMapper.findById(created.ciId())).isPresent();
        assertThat(lockMapper.findAttrCodes(created.ciId())).containsExactly("owner_id");
    }

    @Test
    void rolled_back_write_records_no_audit_and_no_rows() {
        CiWriteResult created = service.write(CiWriteCommand.of("cloud_api", TYPE, KEY, "ecs-1",
                attrs("instance_id", "i-1"), Map.of(), "tester", List.of()));

        RecordingAuditSink sink = new RecordingAuditSink();
        CiWriteService audited = serviceWith(AuditProviders.of(sink));
        TransactionTemplate transaction = new TransactionTemplate(transactionManager);
        transaction.executeWithoutResult(status -> {
            audited.write(lockWrite());
            status.setRollbackOnly();
        });

        assertThat(sink.entries()).isEmpty();
        assertThat(lockMapper.findAttrCodes(created.ciId())).isEmpty();
        assertThat(ciMapper.findById(created.ciId()).orElseThrow().version()).isEqualTo(1L);
        assertThat(historyMapper.countByCi(created.ciId())).isEqualTo(1);
    }

    private CiWriteCommand lockWrite() {
        return CiWriteCommand.of("manual", TYPE, KEY, "ecs-1", attrs("instance_id", "i-1"),
                Map.of(), "tester", List.of("owner_id"));
    }

    private CiWriteService serviceWith(org.springframework.beans.factory.ObjectProvider<AuditSink> sinks) {
        return new CiWriteService(modelService, new UniqueKeyBuilder(), new AuthorityResolver(),
                ciMapper, attrVersionMapper, historyMapper, tagMapper, lockMapper, conflictMapper,
                outboxMapper, sinks);
    }

    private static Map<String, Object> attrs(Object... keyValues) {
        Map<String, Object> attrs = new LinkedHashMap<>();
        for (int i = 0; i < keyValues.length; i += 2) {
            attrs.put((String) keyValues[i], keyValues[i + 1]);
        }
        return attrs;
    }

    @TestConfiguration
    static class TwoSinksConfig {

        @Bean
        public RecordingAuditSink extraAuditSink() {
            return new RecordingAuditSink();
        }
    }
}