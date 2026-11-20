package com.acme.cmdb.core.app;

import com.acme.cmdb.common.error.CmdbException;
import com.acme.cmdb.core.CoreFixtures;
import com.acme.cmdb.core.CoreTestConfig;
import com.acme.cmdb.core.domain.Candidate;
import com.acme.cmdb.core.domain.Ci;
import com.acme.cmdb.core.domain.CiAttrVersion;
import com.acme.cmdb.core.domain.ReconcileConflict;
import com.acme.cmdb.core.infra.CiAttrVersionMapper;
import com.acme.cmdb.core.infra.CiHistoryMapper;
import com.acme.cmdb.core.infra.CiMapper;
import com.acme.cmdb.core.infra.OutboxMapper;
import com.acme.cmdb.core.infra.ReconcileConflictMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.context.junit.jupiter.SpringExtension;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Tests of the package-private multi-observation write entry point (review I1).
 * It lives in {@code com.acme.cmdb.core.app} on purpose: the co-observed
 * candidates are not reachable through the public/HTTP DTO path.
 */
@ExtendWith(SpringExtension.class)
@ContextConfiguration(classes = CoreTestConfig.class)
class CiWriteCandidateTest {

    private static final String TYPE = CoreFixtures.TYPE_CODE;
    private static final String KEY = CoreFixtures.HOST_REF;

    @Autowired
    private CiWriteService service;
    @Autowired
    private CiMapper ciMapper;
    @Autowired
    private CiAttrVersionMapper attrVersionMapper;
    @Autowired
    private CiHistoryMapper historyMapper;
    @Autowired
    private ReconcileConflictMapper conflictMapper;
    @Autowired
    private OutboxMapper outboxMapper;
    @Autowired
    private CoreFixtures fixtures;

    @BeforeEach
    void setUp() {
        fixtures.reset();
        fixtures.ensureHostType();
    }

    @Test
    void multiple_distinct_candidates_open_a_conflict_and_record_every_observation() {
        CiWriteResult created = service.write(cmd("agent", attrs("instance_id", "i-1",
                "conf_owner", "alice")));
        Instant observedAt = Instant.now().plusSeconds(60);

        CiWriteResult conflicted = service.write(
                cmd("import", attrs("instance_id", "i-1")),
                Map.of("conf_owner", List.of(
                        new Candidate("agent", "alice", new BigDecimal("0.90"), observedAt),
                        new Candidate("import", "bob", new BigDecimal("0.90"), observedAt))));

        assertThat(conflicted.conflicts()).containsExactly("conf_owner");
        assertThat(conflicted.version()).isEqualTo(1L);
        assertThat(conflicted.changes()).isEmpty();
        Ci ci = ciMapper.findById(created.ciId()).orElseThrow();
        assertThat(ci.attrs()).containsEntry("conf_owner", "alice");

        List<ReconcileConflict> open = conflictMapper.findOpenByCi(created.ciId());
        assertThat(open).hasSize(1);
        assertThat(open.get(0).candidates()).hasSize(3);
        assertThat(open.get(0).candidates()).extracting(Candidate::source)
                .containsExactly("agent", "import", "agent");
        assertThat(open.get(0).candidates()).extracting(Candidate::value)
                .containsExactly("alice", "bob", "alice");

        List<CiAttrVersion> attrHistory = attrVersionMapper.findByCi(created.ciId()).stream()
                .filter(row -> row.attrCode().equals("conf_owner")).toList();
        assertThat(attrHistory).hasSize(3);
        assertThat(attrHistory).extracting(CiAttrVersion::source)
                .containsExactly("agent", "agent", "import");
        // Review N2: only the creation row is applied; the two observations are not.
        assertThat(attrHistory).filteredOn(CiAttrVersion::applied).hasSize(1);
        assertThat(attrVersionMapper.countAppliedByCiAndAttr(created.ciId(), "conf_owner"))
                .isEqualTo(1);
        assertThat(attrVersionMapper.findLatestByCi(created.ciId()).get("conf_owner").value())
                .isEqualTo("alice");

        // Review N2: writing the actually-stored value afterwards must not create
        // another conflict - the non-applied observation is not the baseline.
        CiWriteResult settled = service.write(cmd("agent", attrs("instance_id", "i-1",
                "conf_owner", "alice")));
        assertThat(settled.conflicts()).isEmpty();
        assertThat(settled.version()).isEqualTo(1L);
        assertThat(conflictMapper.countByCiAndStatus(created.ciId(), "open")).isEqualTo(1);

        assertThat(historyMapper.countByCi(created.ciId())).isEqualTo(1);
        assertThat(outboxMapper.countByAggregate(created.ciId().toString())).isEqualTo(1);
    }

    @Test
    void conflict_on_create_keeps_the_attribute_absent_and_marks_observations() {
        Instant observedAt = Instant.now();

        CiWriteResult created = service.write(cmd("agent", attrs("instance_id", "i-1")),
                Map.of("conf_owner", List.of(
                        new Candidate("agent", "alice", new BigDecimal("0.90"), observedAt),
                        new Candidate("import", "bob", new BigDecimal("0.90"), observedAt))));

        assertThat(created.created()).isTrue();
        assertThat(created.conflicts()).containsExactly("conf_owner");
        assertThat(ciMapper.findById(created.ciId()).orElseThrow().attrs())
                .doesNotContainKey("conf_owner");
        assertThat(attrVersionMapper.findLatestByCi(created.ciId()))
                .doesNotContainKey("conf_owner");
        List<CiAttrVersion> rows = attrVersionMapper.findByCi(created.ciId()).stream()
                .filter(row -> row.attrCode().equals("conf_owner")).toList();
        assertThat(rows).hasSize(2);
        assertThat(rows).allSatisfy(row -> assertThat(row.applied()).isFalse());
        assertThat(conflictMapper.findOpenByCi(created.ciId())).hasSize(1);
    }

    @Test
    void single_explicit_candidate_conflict_records_the_observation() {
        CiWriteResult created = service.write(cmd("agent", attrs("instance_id", "i-1",
                "conf_owner", "alice")));

        CiWriteResult conflicted = service.write(cmd("import", attrs()),
                Map.of("conf_owner", List.of(
                        new Candidate("import", "bob", new BigDecimal("0.80"), Instant.now()))));

        assertThat(conflicted.conflicts()).containsExactly("conf_owner");
        assertThat(conflictMapper.findOpenByCi(created.ciId())).hasSize(1);
        assertThat(conflictMapper.findOpenByCi(created.ciId()).get(0).candidates())
                .extracting(Candidate::source).containsExactly("import", "agent");
        assertThat(attrVersionMapper.countByCiAndAttr(created.ciId(), "conf_owner"))
                .isEqualTo(2);
    }

    @Test
    void confidence_outside_zero_to_one_is_rejected_with_cmdb_4220() {
        service.write(cmd("agent", attrs("instance_id", "i-1")));

        assertThatThrownBy(() -> service.write(cmd("import", attrs()),
                Map.of("conf_owner", List.of(
                        new Candidate("import", "bob", new BigDecimal("1.01"), Instant.now())))))
                .isInstanceOf(CmdbException.class)
                .extracting("code").isEqualTo("CMDB-4220");

        assertThatThrownBy(() -> service.write(cmd("import", attrs()),
                Map.of("conf_owner", List.of(
                        new Candidate("import", "bob", new BigDecimal("-0.01"), Instant.now())))))
                .isInstanceOf(CmdbException.class)
                .extracting("code").isEqualTo("CMDB-4220");
    }

    @Test
    void undeclared_candidate_attribute_is_rejected_with_cmdb_4220() {
        assertThatThrownBy(() -> service.write(cmd("import", attrs("instance_id", "i-1")),
                Map.of("mystery_field", List.of(
                        new Candidate("import", "x", new BigDecimal("0.80"), Instant.now())))))
                .isInstanceOf(CmdbException.class)
                .extracting("code").isEqualTo("CMDB-4220");
    }

    // ------------------------------------------------------------------
    // Helpers
    // ------------------------------------------------------------------

    private static CiWriteCommand cmd(String source, Map<String, Object> attrs) {
        return CiWriteCommand.of(source, TYPE, KEY, "ecs-1", attrs, Map.of(), "tester-" + source,
                List.of());
    }

    private static Map<String, Object> attrs(Object... keyValues) {
        Map<String, Object> attrs = new LinkedHashMap<>();
        for (int i = 0; i < keyValues.length; i += 2) {
            attrs.put((String) keyValues[i], keyValues[i + 1]);
        }
        return attrs;
    }
}