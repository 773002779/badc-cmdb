package com.acme.cmdb.core;

import com.acme.cmdb.common.error.CmdbException;
import com.acme.cmdb.core.app.AuthorityResolver;
import com.acme.cmdb.core.app.CiWriteCommand;
import com.acme.cmdb.core.app.CiWriteResult;
import com.acme.cmdb.core.app.CiWriteService;
import com.acme.cmdb.core.app.UniqueKeyBuilder;
import com.acme.cmdb.core.domain.Candidate;
import com.acme.cmdb.core.domain.Ci;
import com.acme.cmdb.core.domain.CiHistory;
import com.acme.cmdb.core.domain.OutboxEvent;
import com.acme.cmdb.core.domain.ReconcileConflict;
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
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.context.junit.jupiter.SpringExtension;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Integration tests of the single CI write path against a real PostgreSQL 16
 * (zonky embedded, Flyway V1+V2+V3 applied) with a real Spring transaction
 * manager and real mappers. See {@link CoreTestConfig}.
 */
@ExtendWith(SpringExtension.class)
@ContextConfiguration(classes = CoreTestConfig.class)
class CiWriteServiceTest {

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
    private NamedParameterJdbcTemplate named;
    @Autowired
    private JdbcTemplate jdbc;

    @BeforeEach
    void setUp() {
        fixtures.reset();
        fixtures.ensureHostType();
    }

    // ------------------------------------------------------------------
    // Acceptance tests of the task brief
    // ------------------------------------------------------------------

    @Test
    void create_writes_history_and_outbox() {
        CiWriteResult result = service.write(cmd("cloud_api", KEY, "ecs-1",
                Map.of("instance_id", "i-1", "spec", "c6.large.2")));

        assertThat(result.created()).isTrue();
        assertThat(result.version()).isEqualTo(1L);
        assertThat(result.skippedLocked()).isEmpty();
        assertThat(result.conflicts()).isEmpty();

        Ci ci = ciMapper.findById(result.ciId()).orElseThrow();
        assertThat(ci.uniqueKey()).isEqualTo(KEY);
        assertThat(ci.status()).isEqualTo("in_use");
        assertThat(ci.source()).isEqualTo("cloud_api");
        assertThat(ci.version()).isEqualTo(1L);
        assertThat(ci.attrs()).containsEntry("instance_id", "i-1")
                .containsEntry("spec", "c6.large.2");

        assertThat(historyMapper.countByCi(result.ciId())).isEqualTo(1);
        assertThat(outboxMapper.countByAggregate(result.ciId().toString())).isEqualTo(1);
        assertThat(attrVersionMapper.countByCi(result.ciId())).isEqualTo(2);

        CiHistory history = historyMapper.findByCi(result.ciId()).get(0);
        assertThat(history.changeType()).isEqualTo("create");
        assertThat(history.before()).isNull();
        assertThat(history.after()).containsKeys("attrs", "tags", "typeCode", "version");
        assertThat(history.operator()).isEqualTo("tester-cloud_api");

        OutboxEvent event = outboxMapper.findByAggregate(result.ciId().toString()).get(0);
        assertThat(event.aggregateType()).isEqualTo("ci");
        assertThat(event.eventType()).isEqualTo("ci.created");
        assertThat(event.status()).isEqualTo("pending");
        assertThat(event.payload()).containsEntry("ciId", result.ciId().toString());
        assertThat(((Number) event.payload().get("version")).longValue()).isEqualTo(1L);
        assertThat(event.payload()).containsEntry("source", "cloud_api");
        assertThat((List<?>) event.payload().get("changes")).hasSize(3);
    }

    @Test
    void locked_attr_is_skipped_for_cloud_source() {
        CiWriteResult created = service.write(cmd("manual", KEY, "ecs-1",
                Map.of("instance_id", "i-1", "owner_id", "alice", "spec", "c6.large.2"))
                .withLockAttrs(List.of("owner_id")));
        assertThat(created.created()).isTrue();
        assertThat(lockMapper.findAttrCodes(created.ciId())).containsExactly("owner_id");

        int historyBefore = historyMapper.countByCi(created.ciId());
        int outboxBefore = outboxMapper.countByAggregate(created.ciId().toString());
        int ownerVersionsBefore = attrVersionMapper.countByCiAndAttr(created.ciId(), "owner_id");

        CiWriteResult skipped = service.write(cmd("cloud_api", KEY, "ecs-1",
                Map.of("instance_id", "i-1", "owner_id", "bob", "spec", "c6.large.2")));

        assertThat(skipped.created()).isFalse();
        assertThat(skipped.skippedLocked()).containsExactly("owner_id");
        assertThat(skipped.version()).isEqualTo(1L);

        Ci ci = ciMapper.findById(created.ciId()).orElseThrow();
        assertThat(ci.attrs()).containsEntry("owner_id", "alice");
        assertThat(ci.version()).isEqualTo(1L);
        assertThat(historyMapper.countByCi(created.ciId())).isEqualTo(historyBefore);
        assertThat(outboxMapper.countByAggregate(created.ciId().toString())).isEqualTo(outboxBefore);
        assertThat(attrVersionMapper.countByCiAndAttr(created.ciId(), "owner_id"))
                .isEqualTo(ownerVersionsBefore);
    }

    @Test
    void manual_write_may_change_a_locked_attr() {
        CiWriteResult created = service.write(cmd("manual", KEY, "ecs-1",
                Map.of("instance_id", "i-1", "owner_id", "alice"))
                .withLockAttrs(List.of("owner_id")));

        CiWriteResult manual = service.write(cmd("manual", KEY, "ecs-1",
                Map.of("owner_id", "carol")));

        assertThat(manual.created()).isFalse();
        assertThat(manual.version()).isEqualTo(2L);
        assertThat(manual.skippedLocked()).isEmpty();
        assertThat(ciMapper.findById(created.ciId()).orElseThrow().attrs())
                .containsEntry("owner_id", "carol");
    }

    @Test
    void conflicting_sources_create_reconcile_conflict() {
        CiWriteResult created = service.write(cmd("agent", KEY, "ecs-1",
                Map.of("instance_id", "i-1", "owner_id", "alice")));
        Instant observedAt = Instant.now().plusSeconds(60);

        CiWriteResult conflicted = service.write(cmd("import", KEY, "ecs-1",
                Map.of("instance_id", "i-1"))
                .withCandidates(CiWriteCommand.candidateMap("owner_id",
                        new Candidate("agent", "alice", new BigDecimal("1.00"), observedAt),
                        new Candidate("import", "bob", new BigDecimal("1.00"), observedAt))));

        assertThat(conflicted.created()).isFalse();
        assertThat(conflicted.conflicts()).containsExactly("owner_id");
        assertThat(conflicted.version()).isEqualTo(1L);
        assertThat(conflicted.changes()).isEmpty();

        Ci ci = ciMapper.findById(created.ciId()).orElseThrow();
        assertThat(ci.attrs()).containsEntry("owner_id", "alice");
        assertThat(ci.version()).isEqualTo(1L);

        List<ReconcileConflict> open = conflictMapper.findOpenByCi(created.ciId());
        assertThat(open).hasSize(1);
        ReconcileConflict conflict = open.get(0);
        assertThat(conflict.attrCode()).isEqualTo("owner_id");
        assertThat(conflict.status()).isEqualTo("open");
        assertThat(conflict.candidates()).hasSize(3);
        assertThat(conflict.candidates()).extracting(Candidate::source)
                .containsExactly("agent", "import", "agent");
        assertThat(conflict.candidates()).extracting(Candidate::value)
                .containsExactly("alice", "bob", "alice");

        // The conflict row is a side effect of the write but the CI aggregate is untouched:
        assertThat(historyMapper.countByCi(created.ciId())).isEqualTo(1);
        assertThat(outboxMapper.countByAggregate(created.ciId().toString())).isEqualTo(1);
    }

    @Test
    void update_increments_version() {
        CiWriteResult created = service.write(cmd("cloud_api", KEY, "ecs-1",
                Map.of("instance_id", "i-1", "spec", "c6.large.2")));

        CiWriteResult updated = service.write(cmd("cloud_api", KEY, "ecs-1",
                Map.of("instance_id", "i-1", "spec", "c6.xlarge.2")));

        assertThat(updated.created()).isFalse();
        assertThat(updated.version()).isEqualTo(2L);
        assertThat(updated.changes()).extracting(CiWriteResult.Change::field)
                .containsExactly("attrs.spec");
        assertThat(updated.changes().get(0).before()).isEqualTo("c6.large.2");
        assertThat(updated.changes().get(0).after()).isEqualTo("c6.xlarge.2");

        assertThat(ciMapper.findById(created.ciId()).orElseThrow().version()).isEqualTo(2L);
        assertThat(historyMapper.countByCi(created.ciId())).isEqualTo(2);
        assertThat(outboxMapper.countByAggregate(created.ciId().toString())).isEqualTo(2);
        assertThat(attrVersionMapper.countByCiAndAttr(created.ciId(), "spec")).isEqualTo(2);

        List<OutboxEvent> events = outboxMapper.findByAggregate(created.ciId().toString());
        assertThat(events).extracting(OutboxEvent::eventType)
                .containsExactly("ci.created", "ci.updated");
        OutboxEvent updatedEvent = events.get(1);
        assertThat(((Number) updatedEvent.payload().get("version")).longValue()).isEqualTo(2L);
        List<?> changes = (List<?>) updatedEvent.payload().get("changes");
        assertThat(changes).hasSize(1);
        assertThat(changes.get(0)).asInstanceOf(
                        org.assertj.core.api.InstanceOfAssertFactories.MAP)
                .containsEntry("field", "attrs.spec")
                .containsEntry("before", "c6.large.2")
                .containsEntry("after", "c6.xlarge.2");
    }

    @Test
    void noop_write_changes_nothing() {
        CiWriteResult created = service.write(cmd("cloud_api", KEY, "ecs-1",
                Map.of("instance_id", "i-1", "spec", "c6.large.2"))
                .withTags(Map.of("system", "aaa")));
        Ci before = ciMapper.findById(created.ciId()).orElseThrow();

        CiWriteResult noop = service.write(cmd("cloud_api", KEY, "ecs-1",
                Map.of("instance_id", "i-1", "spec", "c6.large.2"))
                .withTags(Map.of("system", "aaa")));

        assertThat(noop.created()).isFalse();
        assertThat(noop.version()).isEqualTo(1L);
        assertThat(noop.changes()).isEmpty();
        assertThat(noop.skippedLocked()).isEmpty();
        assertThat(noop.conflicts()).isEmpty();
        Ci after = ciMapper.findById(created.ciId()).orElseThrow();
        assertThat(after.version()).isEqualTo(1L);
        assertThat(after.updatedAt()).isEqualTo(before.updatedAt());
        assertThat(historyMapper.countByCi(created.ciId())).isEqualTo(1);
        assertThat(outboxMapper.countByAggregate(created.ciId().toString())).isEqualTo(1);
        assertThat(attrVersionMapper.countByCi(created.ciId())).isEqualTo(2);
    }

    // ------------------------------------------------------------------
    // Tags, attribute removal, idempotency of the identity
    // ------------------------------------------------------------------

    @Test
    void tags_are_merged_and_tracked() {
        CiWriteResult created = service.write(cmd("manual", KEY, "ecs-1",
                Map.of("instance_id", "i-1"))
                .withTags(Map.of("system", "aaa", "module", "ticket")));

        CiWriteResult updated = service.write(cmd("manual", KEY, "ecs-1", Map.of())
                .withTags(withNull("module", null, "owner", "li")));

        assertThat(updated.version()).isEqualTo(2L);
        assertThat(tagMapper.findByCi(created.ciId()))
                .containsEntry("system", "aaa")
                .containsEntry("owner", "li")
                .doesNotContainKey("module");
        assertThat(updated.changes()).extracting(CiWriteResult.Change::field)
                .containsExactlyInAnyOrder("tags.module", "tags.owner");
        assertThat(updated.changes()).filteredOn(change -> change.field().equals("tags.module"))
                .singleElement().satisfies(change -> {
                    assertThat(change.before()).isEqualTo("ticket");
                    assertThat(change.after()).isNull();
                });
    }

    @Test
    void null_attribute_removes_value_and_records_history() {
        CiWriteResult created = service.write(cmd("cloud_api", KEY, "ecs-1",
                Map.of("instance_id", "i-1", "spec", "c6.large.2")));

        CiWriteResult updated = service.write(cmd("cloud_api", KEY, "ecs-1", withNull("spec", null)));

        assertThat(updated.version()).isEqualTo(2L);
        assertThat(updated.changes()).extracting(CiWriteResult.Change::field)
                .containsExactly("attrs.spec");
        assertThat(updated.changes().get(0).after()).isNull();
        assertThat(ciMapper.findById(created.ciId()).orElseThrow().attrs())
                .doesNotContainKey("spec");

        var latest = attrVersionMapper.findLatestByCi(created.ciId()).get("spec");
        assertThat(latest).isNotNull();
        assertThat(latest.value()).isNull();
        assertThat(historyMapper.findByCi(created.ciId()).get(1).changeType()).isEqualTo("update");
    }

    @Test
    void unique_key_is_normalized_before_lookup() {
        CiWriteResult created = service.write(cmd("cloud_api", "Huawei:1:CN-North-4:ECS:I-1",
                "ecs-1", Map.of("instance_id", "i-1", "spec", "c6.large.2")));

        assertThat(ciMapper.findById(created.ciId()).orElseThrow().uniqueKey()).isEqualTo(KEY);

        CiWriteResult updated = service.write(cmd("cloud_api", KEY, "ecs-1",
                Map.of("instance_id", "i-1", "spec", "c6.xlarge.2")));

        assertThat(updated.ciId()).isEqualTo(created.ciId());
        assertThat(updated.created()).isFalse();
        assertThat(updated.version()).isEqualTo(2L);
    }

    // ------------------------------------------------------------------
    // Failure semantics
    // ------------------------------------------------------------------

    @Test
    void optimistic_lock_mismatch_throws_cmdb_4120() {
        CiWriteResult created = service.write(cmd("cloud_api", KEY, "ecs-1",
                Map.of("instance_id", "i-1", "spec", "c6.large.2")));

        assertThatThrownBy(() -> service.write(cmd("cloud_api", KEY, "ecs-1",
                Map.of("instance_id", "i-1", "spec", "c6.xlarge.2"))
                .withExpectedVersion(99L)))
                .isInstanceOf(CmdbException.class)
                .extracting("code").isEqualTo("CMDB-4120");

        assertThat(ciMapper.findById(created.ciId()).orElseThrow().version()).isEqualTo(1L);
        assertThat(historyMapper.countByCi(created.ciId())).isEqualTo(1);

        CiWriteResult updated = service.write(cmd("cloud_api", KEY, "ecs-1",
                Map.of("instance_id", "i-1", "spec", "c6.xlarge.2"))
                .withExpectedVersion(1L));
        assertThat(updated.version()).isEqualTo(2L);
    }

    @Test
    void duplicate_unique_key_insert_maps_to_cmdb_4091() {
        service.write(cmd("cloud_api", KEY, "ecs-1", Map.of("instance_id", "i-1")));

        // Simulates the race: the existence check misses the row, the unique index
        // still rejects the insert.
        CiMapper racingMapper = new CiMapper(named) {
            @Override
            public Optional<Ci> findByTypeIdAndUniqueKey(long typeId, String uniqueKey) {
                return Optional.empty();
            }
        };
        CiWriteService racing = new CiWriteService(modelService, new UniqueKeyBuilder(),
                new AuthorityResolver(), racingMapper, attrVersionMapper, historyMapper,
                tagMapper, lockMapper, conflictMapper, outboxMapper);

        assertThatThrownBy(() -> racing.write(cmd("cloud_api", KEY, "ecs-1",
                Map.of("instance_id", "i-1"))))
                .isInstanceOf(CmdbException.class)
                .extracting("code").isEqualTo("CMDB-4091");

        assertThat(jdbc.queryForObject("SELECT count(*) FROM ci WHERE unique_key = ?",
                Integer.class, KEY)).isEqualTo(1);
    }

    @Test
    void rejects_unknown_type_invalid_attrs_and_non_manual_locks() {
        assertThatThrownBy(() -> service.write(CiWriteCommand.of("cloud_api", "does_not_exist",
                KEY, "ecs-1", Map.of("instance_id", "i-1"))))
                .isInstanceOf(CmdbException.class)
                .extracting("code").isEqualTo("CMDB-4040");

        assertThatThrownBy(() -> service.write(cmd("cloud_api", KEY, "ecs-1",
                Map.of("spec", "c6.large.2"))))
                .isInstanceOf(CmdbException.class)
                .extracting("code").isEqualTo("CMDB-4220");

        assertThatThrownBy(() -> service.write(cmd("bogus_source", KEY, "ecs-1",
                Map.of("instance_id", "i-1"))))
                .isInstanceOf(CmdbException.class)
                .extracting("code").isEqualTo("CMDB-4001");

        assertThatThrownBy(() -> service.write(cmd("cloud_api", KEY, "ecs-1",
                Map.of("instance_id", "i-1")).withLockAttrs(List.of("spec"))))
                .isInstanceOf(CmdbException.class)
                .extracting("code").isEqualTo("CMDB-4001");
    }

    // ------------------------------------------------------------------
    // Helpers
    // ------------------------------------------------------------------

    private static CiWriteCommand cmd(String source, String uniqueKey, String name,
                                      Map<String, Object> attrs) {
        return CiWriteCommand.of(source, TYPE, uniqueKey, name, attrs, Map.of(),
                "tester-" + source, List.of());
    }

    private static Map<String, Object> withNull(String key, Object value) {
        Map<String, Object> attrs = new LinkedHashMap<>();
        attrs.put(key, value);
        return attrs;
    }

    private static Map<String, String> withNull(String key1, String value1, String key2,
                                                String value2) {
        Map<String, String> tags = new LinkedHashMap<>();
        tags.put(key1, value1);
        tags.put(key2, value2);
        return tags;
    }
}