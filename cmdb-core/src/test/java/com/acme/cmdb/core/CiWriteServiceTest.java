package com.acme.cmdb.core;

import com.acme.cmdb.common.audit.AuditEntry;
import com.acme.cmdb.common.error.CmdbException;
import com.acme.cmdb.core.app.AuthorityResolver;
import com.acme.cmdb.core.app.CiWriteCommand;
import com.acme.cmdb.core.app.CiWriteResult;
import com.acme.cmdb.core.app.CiWriteService;
import com.acme.cmdb.core.app.UniqueKeyBuilder;
import com.acme.cmdb.core.domain.Candidate;
import com.acme.cmdb.core.domain.Ci;
import com.acme.cmdb.core.domain.CiAttrVersion;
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
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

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
    private RecordingAuditSink auditSink;
    @Autowired
    private CoreFixtures fixtures;
    @Autowired
    private NamedParameterJdbcTemplate named;
    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private PlatformTransactionManager transactionManager;

    @BeforeEach
    void setUp() {
        fixtures.reset();
        fixtures.ensureHostType();
        auditSink.clear();
    }

    // ------------------------------------------------------------------
    // Create / update / no-op
    // ------------------------------------------------------------------

    @Test
    void create_writes_history_and_outbox() {
        CiWriteResult result = service.write(cmd("cloud_api",
                attrs("instance_id", "i-1", "spec", "c6.large.2"))
                .withStatus("maintain")
                .withEnv("prod")
                .withOwnerId(1024L)
                .withOrgUnitId(37L)
                .withTags(tags("system", "aaa"))
                .withRequestId("req-create"));

        assertThat(result.created()).isTrue();
        assertThat(result.version()).isEqualTo(1L);
        assertThat(result.skippedLocked()).isEmpty();
        assertThat(result.conflicts()).isEmpty();

        Ci ci = ciMapper.findById(result.ciId()).orElseThrow();
        assertThat(ci.uniqueKey()).isEqualTo(KEY);
        assertThat(ci.status()).isEqualTo("maintain");
        assertThat(ci.env()).isEqualTo("prod");
        assertThat(ci.ownerId()).isEqualTo(1024L);
        assertThat(ci.orgUnitId()).isEqualTo(37L);
        assertThat(ci.attrs()).containsEntry("instance_id", "i-1")
                .containsEntry("spec", "c6.large.2");

        assertThat(historyMapper.countByCi(result.ciId())).isEqualTo(1);
        assertThat(outboxMapper.countByAggregate(result.ciId().toString())).isEqualTo(1);
        assertThat(attrVersionMapper.countByCi(result.ciId())).isEqualTo(2);

        CiHistory history = historyMapper.findByCi(result.ciId()).get(0);
        assertThat(history.changeType()).isEqualTo("create");
        assertThat(history.requestId()).isEqualTo("req-create");
        assertThat(history.before()).isNull();
        assertThat(history.after()).containsEntry("status", "maintain")
                .containsEntry("env", "prod");
        assertThat(((Number) history.after().get("ownerId")).longValue()).isEqualTo(1024L);
        assertThat(attrVersionMapper.findByCi(result.ciId()))
                .extracting(CiAttrVersion::requestId).containsOnly("req-create");

        OutboxEvent event = outboxMapper.findByAggregate(result.ciId().toString()).get(0);
        assertThat(event.tenantId()).isEqualTo("default");
        assertThat(event.aggregateType()).isEqualTo("ci");
        assertThat(event.eventType()).isEqualTo("ci.created");
        assertThat(event.payload()).containsEntry("ciId", result.ciId().toString());
        assertThat(((Number) event.payload().get("version")).longValue()).isEqualTo(1L);
        assertThat(event.payload()).containsEntry("source", "cloud_api");
        // name + status + env + owner_id + org_unit_id + 2 attrs + 1 tag
        assertThat((List<?>) event.payload().get("changes")).hasSize(8);
    }

    @Test
    void update_increments_version_and_recorded_only_changed_attributes() {
        CiWriteResult created = service.write(cmd("cloud_api",
                attrs("instance_id", "i-1", "spec", "c6.large.2")));

        CiWriteResult updated = service.write(cmd("cloud_api", attrs("spec", "c6.xlarge.2")));

        assertThat(updated.created()).isFalse();
        assertThat(updated.version()).isEqualTo(2L);
        assertThat(updated.changes()).extracting(CiWriteResult.Change::field)
                .containsExactly("attrs.spec");
        assertThat(updated.changes().get(0).before()).isEqualTo("c6.large.2");
        assertThat(updated.changes().get(0).after()).isEqualTo("c6.xlarge.2");

        assertThat(ciMapper.findById(created.ciId()).orElseThrow().version()).isEqualTo(2L);
        // "changed attributes only": instance_id was not re-written.
        assertThat(attrVersionMapper.countByCi(created.ciId())).isEqualTo(3);
        assertThat(attrVersionMapper.countByCiAndAttr(created.ciId(), "instance_id")).isEqualTo(1);
        assertThat(attrVersionMapper.countByCiAndAttr(created.ciId(), "spec")).isEqualTo(2);
        assertThat(historyMapper.countByCi(created.ciId())).isEqualTo(2);
        assertThat(outboxMapper.countByAggregate(created.ciId().toString())).isEqualTo(2);
    }

    @Test
    void version_grows_one_two_three_and_noop_between_does_not_change_it() {
        CiWriteResult created = service.write(cmd("cloud_api",
                attrs("instance_id", "i-1", "spec", "c6.large.2")));
        CiWriteResult second = service.write(cmd("cloud_api", attrs("spec", "c6.xlarge.2")));
        CiWriteResult noop = service.write(cmd("cloud_api", attrs("spec", "c6.xlarge.2")));
        CiWriteResult third = service.write(cmd("cloud_api", attrs("zone", "cn-north-4a")));

        assertThat(created.version()).isEqualTo(1L);
        assertThat(second.version()).isEqualTo(2L);
        assertThat(noop.version()).isEqualTo(2L);
        assertThat(noop.changes()).isEmpty();
        assertThat(third.version()).isEqualTo(3L);
        assertThat(historyMapper.countByCi(created.ciId())).isEqualTo(3);
        assertThat(outboxMapper.countByAggregate(created.ciId().toString())).isEqualTo(3);
        assertThat(attrVersionMapper.countByCi(created.ciId())).isEqualTo(4);
    }

    @Test
    void noop_write_changes_nothing() {
        CiWriteResult created = service.write(cmd("cloud_api",
                attrs("instance_id", "i-1", "spec", "c6.large.2"))
                .withTags(tags("system", "aaa")));
        Ci before = ciMapper.findById(created.ciId()).orElseThrow();

        CiWriteResult noop = service.write(cmd("cloud_api",
                attrs("instance_id", "i-1", "spec", "c6.large.2"))
                .withTags(tags("system", "aaa")));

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

    @Test
    void core_columns_participate_in_change_detection_and_history() {
        CiWriteResult created = service.write(CiWriteCommand.of("manual", TYPE, KEY, "ecs-1",
                attrs("instance_id", "i-1"))
                .withEnv("prod").withOwnerId(1L).withOrgUnitId(10L));

        CiWriteResult updated = service.write(CiWriteCommand.of("manual", TYPE, KEY, "ecs-1",
                attrs())
                .withStatus("maintain").withEnv("staging").withOwnerId(2L).withOrgUnitId(20L));

        assertThat(updated.version()).isEqualTo(2L);
        assertThat(updated.changes()).extracting(CiWriteResult.Change::field)
                .containsExactlyInAnyOrder("status", "env", "owner_id", "org_unit_id");
        Ci ci = ciMapper.findById(created.ciId()).orElseThrow();
        assertThat(ci.status()).isEqualTo("maintain");
        assertThat(ci.env()).isEqualTo("staging");
        assertThat(ci.ownerId()).isEqualTo(2L);
        assertThat(ci.orgUnitId()).isEqualTo(20L);
        CiHistory update = historyMapper.findByCi(created.ciId()).get(1);
        assertThat(update.before()).containsEntry("env", "prod");
        assertThat(update.after()).containsEntry("env", "staging");
        assertThat(((Number) update.after().get("ownerId")).longValue()).isEqualTo(2L);
    }

    // ------------------------------------------------------------------
    // Locks (review C1/C2)
    // ------------------------------------------------------------------

    @Test
    void locked_core_column_is_skipped_for_cloud_source_and_audited() {
        CiWriteResult created = service.write(cmd("manual", attrs("instance_id", "i-1"))
                .withOwnerId(1024L)
                .withLockAttrs(List.of("owner_id"))
                .withRequestId("req-lock"));
        assertThat(created.created()).isTrue();
        assertThat(lockMapper.findAttrCodes(created.ciId())).containsExactly("owner_id");
        assertThat(auditSink.byAction("ci.lock")).hasSize(1);
        assertThat(auditSink.byAction("ci.lock").get(0).objectId())
                .isEqualTo(created.ciId().toString());
        assertThat(auditSink.byAction("ci.lock").get(0).requestId()).isEqualTo("req-lock");

        CiWriteResult skipped = service.write(cmd("cloud_api", attrs("instance_id", "i-1"))
                .withOwnerId(2048L)
                .withRequestId("req-skip"));

        assertThat(skipped.created()).isFalse();
        assertThat(skipped.skippedLocked()).containsExactly("owner_id");
        assertThat(skipped.version()).isEqualTo(1L);
        Ci ci = ciMapper.findById(created.ciId()).orElseThrow();
        assertThat(ci.ownerId()).isEqualTo(1024L);
        assertThat(ci.version()).isEqualTo(1L);

        List<AuditEntry> skipAudits = auditSink.byAction("ci.skip_locked");
        assertThat(skipAudits).hasSize(1);
        AuditEntry skip = skipAudits.get(0);
        assertThat(skip.actor()).isEqualTo("tester-cloud_api");
        assertThat(skip.objectType()).isEqualTo("ci");
        assertThat(skip.objectId()).isEqualTo(created.ciId().toString());
        assertThat(skip.requestId()).isEqualTo("req-skip");
        assertThat(skip.beforeJson()).contains("\"source\":\"cloud_api\"")
                .contains("\"skippedLocked\":[\"owner_id\"]");
        assertThat(skip.afterJson()).contains("\"source\":\"cloud_api\"")
                .contains("\"skippedLocked\":[\"owner_id\"]");

        CiWriteResult manual = service.write(cmd("manual", attrs()) .withOwnerId(2048L));
        assertThat(manual.version()).isEqualTo(2L);
        assertThat(ciMapper.findById(created.ciId()).orElseThrow().ownerId()).isEqualTo(2048L);
    }

    @Test
    void locked_attribute_is_skipped_for_cloud_source() {
        CiWriteResult created = service.write(cmd("manual", attrs("instance_id", "i-1",
                "spec", "c6.large.2"))
                .withLockAttrs(List.of("spec")));

        CiWriteResult skipped = service.write(cmd("cloud_api", attrs("spec", "c6.xlarge.2")));

        assertThat(skipped.skippedLocked()).containsExactly("spec");
        assertThat(skipped.version()).isEqualTo(1L);
        assertThat(ciMapper.findById(created.ciId()).orElseThrow().attrs())
                .containsEntry("spec", "c6.large.2");
        assertThat(auditSink.byAction("ci.skip_locked")).hasSize(1);
    }

    @Test
    void lock_only_write_bumps_version_and_serializes_the_collector() {
        CiWriteResult created = service.write(cmd("cloud_api", attrs("instance_id", "i-1")));

        CiWriteResult locked = service.write(cmd("manual", attrs())
                .withLockAttrs(List.of("owner_id")));

        assertThat(locked.version()).isEqualTo(2L);
        assertThat(locked.changes()).isEmpty();
        assertThat(locked.lockChanges())
                .containsExactly(new CiWriteResult.LockChange("owner_id", "add"));
        assertThat(lockMapper.findAttrCodes(created.ciId())).containsExactly("owner_id");
        assertThat(historyMapper.countByCi(created.ciId())).isEqualTo(2);
        CiHistory lockHistory = historyMapper.findByCi(created.ciId()).get(1);
        assertThat(lockHistory.changeType()).isEqualTo("update");
        assertThat(lockHistory.before()).containsKeys("id", "typeCode", "name", "status", "attrs")
                .doesNotContainKey("lockedAttrs");
        assertThat(((Number) lockHistory.before().get("version")).longValue()).isEqualTo(1L);
        assertThat(((Number) lockHistory.after().get("version")).longValue()).isEqualTo(2L);
        assertThat(auditSink.byAction("ci.lock")).hasSize(1);
        assertThat(auditSink.byAction("ci.lock").get(0).afterJson())
                .contains("\"lockedAttrs\":[\"owner_id\"]");

        // Review N1: a lock-only write bumps the version and emits exactly one
        // ci.updated event; consumers never see a version without an event.
        List<OutboxEvent> events = outboxMapper.findByAggregate(created.ciId().toString());
        assertThat(events).extracting(OutboxEvent::eventType)
                .containsExactly("ci.created", "ci.updated");
        assertThat(((Number) events.get(1).payload().get("version")).longValue()).isEqualTo(2L);
        assertThat((List<?>) events.get(1).payload().get("changes")).isEmpty();
        List<?> locks = (List<?>) events.get(1).payload().get("locks");
        assertThat(locks).singleElement()
                .isEqualTo(Map.of("code", "owner_id", "action", "add"));

        // A collector that read the pre-lock state cannot overwrite the field.
        assertThatThrownBy(() -> service.write(cmd("cloud_api", attrs())
                .withOwnerId(99L)
                .withExpectedVersion(1L)))
                .isInstanceOf(CmdbException.class)
                .extracting("code").isEqualTo("CMDB-4120");

        CiWriteResult late = service.write(cmd("cloud_api", attrs()).withOwnerId(99L));
        assertThat(late.skippedLocked()).containsExactly("owner_id");
        assertThat(ciMapper.findById(created.ciId()).orElseThrow().ownerId()).isNull();
    }

    @Test
    void audit_sink_is_optional_and_never_fails_the_write() {
        CiWriteResult created = service.write(cmd("manual", attrs("instance_id", "i-1"))
                .withOwnerId(1024L)
                .withLockAttrs(List.of("owner_id")));
        CiWriteService withoutAudit = new CiWriteService(modelService, new UniqueKeyBuilder(),
                new AuthorityResolver(), ciMapper, attrVersionMapper, historyMapper, tagMapper,
                lockMapper, conflictMapper, outboxMapper, AuditProviders.none());

        CiWriteResult skipped = withoutAudit.write(cmd("cloud_api", attrs())
                .withOwnerId(2048L));

        assertThat(skipped.skippedLocked()).containsExactly("owner_id");
        assertThat(ciMapper.findById(created.ciId()).orElseThrow().ownerId()).isEqualTo(1024L);
    }

    // ------------------------------------------------------------------
    // Authority / conflicts (review I1)
    // ------------------------------------------------------------------

    @Test
    void conflicting_single_observation_keeps_stored_and_records_observation() {
        CiWriteResult created = service.write(cmd("agent", attrs("instance_id", "i-1",
                "conf_owner", "alice")));
        assertThat(created.version()).isEqualTo(1L);

        CiWriteResult conflicted = service.write(cmd("cloud_api", attrs("conf_owner", "bob")));

        assertThat(conflicted.conflicts()).containsExactly("conf_owner");
        assertThat(conflicted.version()).isEqualTo(1L);
        assertThat(conflicted.changes()).isEmpty();
        assertThat(ciMapper.findById(created.ciId()).orElseThrow().attrs())
                .containsEntry("conf_owner", "alice");

        List<ReconcileConflict> open = conflictMapper.findOpenByCi(created.ciId());
        assertThat(open).hasSize(1);
        assertThat(open.get(0).attrCode()).isEqualTo("conf_owner");
        assertThat(open.get(0).status()).isEqualTo("open");
        assertThat(open.get(0).candidates()).extracting(Candidate::source)
                .containsExactly("cloud_api", "agent");
        assertThat(open.get(0).candidates()).extracting(Candidate::value)
                .containsExactly("bob", "alice");

        // The losing observation is not dropped: it is recorded in ci_attr_version
        // with applied=false and must not become the stored-value baseline.
        List<CiAttrVersion> history = attrVersionMapper.findByCi(created.ciId());
        assertThat(history).filteredOn(row -> row.attrCode().equals("conf_owner")).hasSize(2);
        CiAttrVersion observation = history.stream()
                .filter(row -> row.attrCode().equals("conf_owner"))
                .reduce((first, second) -> second).orElseThrow();
        assertThat(observation.value()).isEqualTo("bob");
        assertThat(observation.source()).isEqualTo("cloud_api");
        assertThat(observation.applied()).isFalse();
        assertThat(attrVersionMapper.countAppliedByCiAndAttr(created.ciId(), "conf_owner"))
                .isEqualTo(1);
        assertThat(attrVersionMapper.findLatestByCi(created.ciId()).get("conf_owner").value())
                .isEqualTo("alice");

        // Review N2: a subsequent write of the actually-stored value must not
        // produce a new conflict (the baseline is the applied row, not bob).
        CiWriteResult settled = service.write(cmd("agent", attrs("conf_owner", "alice")));
        assertThat(settled.conflicts()).isEmpty();
        assertThat(conflictMapper.countByCiAndStatus(created.ciId(), "open")).isEqualTo(1);
        assertThat(settled.version()).isEqualTo(1L);

        assertThat(historyMapper.countByCi(created.ciId())).isEqualTo(1);
        assertThat(outboxMapper.countByAggregate(created.ciId().toString())).isEqualTo(1);
    }

    @Test
    void authority_source_overwrites_without_conflict() {
        CiWriteResult created = service.write(cmd("manual", attrs("instance_id", "i-1",
                "conf_owner", "alice")));

        CiWriteResult updated = service.write(cmd("manual", attrs("conf_owner", "carol")));

        assertThat(updated.version()).isEqualTo(2L);
        assertThat(updated.conflicts()).isEmpty();
        assertThat(conflictMapper.countByCiAndStatus(created.ciId(), "open")).isZero();
        assertThat(ciMapper.findById(created.ciId()).orElseThrow().attrs())
                .containsEntry("conf_owner", "carol");
        assertThat(attrVersionMapper.countByCiAndAttr(created.ciId(), "conf_owner")).isEqualTo(2);
    }

    @Test
    void stored_authority_source_blocks_incoming_without_conflict() {
        CiWriteResult created = service.write(cmd("manual", attrs("instance_id", "i-1",
                "conf_owner", "alice")));

        CiWriteResult ignored = service.write(cmd("agent", attrs("conf_owner", "bob")));

        assertThat(ignored.version()).isEqualTo(1L);
        assertThat(ignored.conflicts()).isEmpty();
        assertThat(conflictMapper.countByCiAndStatus(created.ciId(), "open")).isZero();
        assertThat(ciMapper.findById(created.ciId()).orElseThrow().attrs())
                .containsEntry("conf_owner", "alice");
        // Review I1-gap: the overridden observation is recorded with applied=false.
        assertThat(attrVersionMapper.countByCiAndAttr(created.ciId(), "conf_owner")).isEqualTo(2);
        assertThat(attrVersionMapper.countAppliedByCiAndAttr(created.ciId(), "conf_owner"))
                .isEqualTo(1);
        CiAttrVersion observation = attrVersionMapper.findByCi(created.ciId()).stream()
                .filter(row -> row.attrCode().equals("conf_owner") && !row.applied())
                .findFirst().orElseThrow();
        assertThat(observation.value()).isEqualTo("bob");
        assertThat(observation.source()).isEqualTo("agent");
    }

    // ------------------------------------------------------------------
    // Idempotency, tags, datetime
    // ------------------------------------------------------------------

    @Test
    void tags_are_merged_and_tracked() {
        CiWriteResult created = service.write(cmd("manual", attrs("instance_id", "i-1"))
                .withTags(tags("system", "aaa", "module", "ticket")));

        CiWriteResult updated = service.write(cmd("manual", attrs())
                .withTags(tags("module", null, "owner", "li")));

        assertThat(updated.version()).isEqualTo(2L);
        assertThat(tagMapper.findByCi(created.ciId()))
                .containsEntry("system", "aaa")
                .containsEntry("owner", "li")
                .doesNotContainKey("module");
        assertThat(updated.changes()).extracting(CiWriteResult.Change::field)
                .containsExactlyInAnyOrder("tags.module", "tags.owner");
    }

    @Test
    void null_attribute_removes_value_and_records_history() {
        CiWriteResult created = service.write(cmd("cloud_api",
                attrs("instance_id", "i-1", "spec", "c6.large.2")));

        CiWriteResult updated = service.write(cmd("cloud_api", attrs("spec", null)));

        assertThat(updated.version()).isEqualTo(2L);
        assertThat(updated.changes()).extracting(CiWriteResult.Change::field)
                .containsExactly("attrs.spec");
        assertThat(updated.changes().get(0).after()).isNull();
        assertThat(ciMapper.findById(created.ciId()).orElseThrow().attrs())
                .doesNotContainKey("spec");
        CiAttrVersion latest = attrVersionMapper.findLatestByCi(created.ciId()).get("spec");
        assertThat(latest.value()).isNull();
    }

    @Test
    void datetime_attribute_round_trips_and_is_idempotent() {
        // installed_at is agent-authoritative, so the agent source may update it.
        CiWriteResult created = service.write(cmd("agent",
                attrs("instance_id", "i-1", "installed_at", "2026-10-19T13:20:00+00:00")));

        Ci ci = ciMapper.findById(created.ciId()).orElseThrow();
        // Stored in one canonical form: Instant.toString().
        assertThat(ci.attrs()).containsEntry("installed_at", "2026-10-19T13:20:00Z");

        // Review N6: the same instant expressed as Instant/Z, as OffsetDateTime
        // with +00:00, and as a zoneless string must all be no-ops.
        CiWriteResult asInstant = service.write(cmd("agent",
                attrs("installed_at", Instant.parse("2026-10-19T13:20:00Z"))));
        assertThat(asInstant.version()).isEqualTo(1L);
        assertThat(asInstant.changes()).isEmpty();

        CiWriteResult asOffset = service.write(cmd("agent",
                attrs("installed_at", java.time.OffsetDateTime.parse("2026-10-19T13:20:00+00:00"))));
        assertThat(asOffset.version()).isEqualTo(1L);
        assertThat(asOffset.changes()).isEmpty();

        CiWriteResult asZoneless = service.write(cmd("agent",
                attrs("installed_at", "2026-10-19T13:20:00")));
        assertThat(asZoneless.version()).isEqualTo(1L);
        assertThat(asZoneless.changes()).isEmpty();

        CiWriteResult updated = service.write(cmd("agent",
                attrs("installed_at", Instant.parse("2026-11-21T11:30:00Z"))));
        assertThat(updated.version()).isEqualTo(2L);
        assertThat(ciMapper.findById(created.ciId()).orElseThrow().attrs())
                .containsEntry("installed_at", "2026-11-21T11:30:00Z");
    }

    // ------------------------------------------------------------------
    // Unique key (review I5)
    // ------------------------------------------------------------------

    @Test
    void unique_key_is_normalized_before_lookup() {
        CiWriteResult created = service.write(cmd("cloud_api", " Huawei\u00A0:1:CN-North-4:ECS:I-1 ",
                attrs("instance_id", "i-1", "spec", "c6.large.2")));

        assertThat(ciMapper.findById(created.ciId()).orElseThrow().uniqueKey()).isEqualTo(KEY);

        CiWriteResult updated = service.write(cmd("cloud_api", KEY, attrs("spec", "c6.xlarge.2")));

        assertThat(updated.ciId()).isEqualTo(created.ciId());
        assertThat(updated.version()).isEqualTo(2L);
    }

    @Test
    void over_long_unique_key_is_hashed_on_write() {
        String rawKey = "huawei:1:cn-north-4:ecs:" + "x".repeat(600);
        CiWriteResult created = service.write(cmd("cloud_api", rawKey,
                attrs("instance_id", "i-1", "spec", "c6.large.2")));

        String storedKey = ciMapper.findById(created.ciId()).orElseThrow().uniqueKey();
        assertThat(storedKey).hasSize(512);
        assertThat(storedKey).matches(".*:[0-9a-f]{32}$");

        CiWriteResult updated = service.write(cmd("cloud_api", rawKey,
                attrs("spec", "c6.xlarge.2")));
        assertThat(updated.ciId()).isEqualTo(created.ciId());
        assertThat(updated.version()).isEqualTo(2L);
    }

    // ------------------------------------------------------------------
    // request id / optimistic lock / failure semantics
    // ------------------------------------------------------------------

    @Test
    void request_id_is_persisted_into_attr_version_and_history() {
        CiWriteResult created = service.write(cmd("cloud_api", attrs("instance_id", "i-1"))
                .withRequestId("batch-1"));
        assertThat(attrVersionMapper.findByCi(created.ciId()))
                .extracting(CiAttrVersion::requestId).containsOnly("batch-1");
        assertThat(historyMapper.findByCi(created.ciId()))
                .extracting(CiHistory::requestId).containsOnly("batch-1");

        service.write(cmd("cloud_api", attrs("spec", "c6.large.2")).withRequestId("batch-2"));

        assertThat(historyMapper.findByCi(created.ciId())).extracting(CiHistory::requestId)
                .containsExactly("batch-1", "batch-2");
        assertThat(attrVersionMapper.findLatestByCi(created.ciId()).get("spec").requestId())
                .isEqualTo("batch-2");
    }

    @Test
    void optimistic_lock_mismatch_throws_cmdb_4120_with_versions() {
        CiWriteResult created = service.write(cmd("cloud_api", attrs("instance_id", "i-1")));

        CmdbException stale = catchCmdb(() -> service.write(cmd("cloud_api",
                attrs("spec", "c6.large.2")).withExpectedVersion(99L)));
        assertThat(stale.code()).isEqualTo("CMDB-4120");
        assertThat(successDetails(stale))
                .containsEntry("expectedVersion", 99L)
                .containsEntry("actualVersion", 1L);

        // A second service instance (real transaction via TransactionTemplate)
        // performs the update that makes the first instance's version stale.
        CiWriteService secondInstance = new CiWriteService(modelService, new UniqueKeyBuilder(),
                new AuthorityResolver(), ciMapper, attrVersionMapper, historyMapper, tagMapper,
                lockMapper, conflictMapper, outboxMapper, AuditProviders.none());
        TransactionTemplate transaction = new TransactionTemplate(transactionManager);
        CiWriteResult updated = transaction.execute(status -> secondInstance.write(
                cmd("cloud_api", attrs("spec", "c6.large.2")).withExpectedVersion(1L)));
        assertThat(updated).isNotNull();
        assertThat(updated.version()).isEqualTo(2L);

        CmdbException staleAgain = catchCmdb(() -> service.write(cmd("cloud_api",
                attrs("spec", "c6.xlarge.2")).withExpectedVersion(1L)));
        assertThat(staleAgain.code()).isEqualTo("CMDB-4120");
        assertThat(successDetails(staleAgain))
                .containsEntry("expectedVersion", 1L)
                .containsEntry("actualVersion", 2L);
        assertThat(ciMapper.findById(created.ciId()).orElseThrow().version()).isEqualTo(2L);
    }

    @Test
    void duplicate_unique_key_insert_maps_to_cmdb_4091() {
        service.write(cmd("cloud_api", attrs("instance_id", "i-1")));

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
                tagMapper, lockMapper, conflictMapper, outboxMapper, AuditProviders.none());

        assertThatThrownBy(() -> racing.write(cmd("cloud_api", attrs("instance_id", "i-1"))))
                .isInstanceOf(CmdbException.class)
                .extracting("code").isEqualTo("CMDB-4091");

        assertThat(jdbc.queryForObject("SELECT count(*) FROM ci WHERE unique_key = ?",
                Integer.class, KEY)).isEqualTo(1);
    }

    @Test
    void rejects_unknown_type_attributes_and_invalid_commands() {
        assertThatThrownBy(() -> service.write(CiWriteCommand.of("cloud_api", "does_not_exist",
                KEY, "ecs-1", attrs("instance_id", "i-1"))))
                .isInstanceOf(CmdbException.class)
                .extracting("code").isEqualTo("CMDB-4040");

        CmdbException unknownAttr = catchCmdb(() -> service.write(cmd("cloud_api",
                attrs("mystery_field", "x"))));
        assertThat(unknownAttr.code()).isEqualTo("CMDB-4220");
        assertThat(fields(unknownAttr)).containsKey("mystery_field");

        assertThatThrownBy(() -> service.write(cmd("bogus_source", attrs("instance_id", "i-1"))))
                .isInstanceOf(CmdbException.class)
                .extracting("code").isEqualTo("CMDB-4001");

        assertThatThrownBy(() -> service.write(cmd("cloud_api", attrs("instance_id", "i-1"))
                .withLockAttrs(List.of("spec"))))
                .isInstanceOf(CmdbException.class)
                .extracting("code").isEqualTo("CMDB-4001");

        assertThatThrownBy(() -> service.write(cmd("cloud_api", attrs("instance_id", "i-1"))
                .withName("")))
                .isInstanceOf(CmdbException.class)
                .extracting("code").isEqualTo("CMDB-4001");

        assertThatThrownBy(() -> service.write(cmd("cloud_api", attrs("instance_id", "i-1"))
                .withExpectedVersion(0L)))
                .isInstanceOf(CmdbException.class)
                .extracting("code").isEqualTo("CMDB-4001");
    }

    @Test
    void data_change_with_new_lock_writes_one_history_row_and_one_event() {
        CiWriteResult created = service.write(cmd("agent", attrs("instance_id", "i-1",
                "conf_owner", "alice")));

        CiWriteResult result = service.write(cmd("manual", attrs("conf_owner", "carol"))
                .withLockAttrs(List.of("owner_id")));

        assertThat(result.version()).isEqualTo(2L);
        assertThat(result.changes()).extracting(CiWriteResult.Change::field)
                .containsExactly("attrs.conf_owner");
        assertThat(result.lockChanges())
                .containsExactly(new CiWriteResult.LockChange("owner_id", "add"));

        // Review NB1: exactly ONE ci_history(update) row per version bump.
        assertThat(historyMapper.countByCi(created.ciId())).isEqualTo(2);
        CiHistory update = historyMapper.findByCi(created.ciId()).get(1);
        assertThat(((Number) update.before().get("version")).longValue()).isEqualTo(1L);
        assertThat(((Number) update.after().get("version")).longValue()).isEqualTo(2L);
        assertThat(update.after()).containsEntry("attrs",
                Map.of("instance_id", "i-1", "conf_owner", "carol"));

        // One event for the new version, carrying both the data and lock deltas.
        List<OutboxEvent> events = outboxMapper.findByAggregate(created.ciId().toString());
        assertThat(events).hasSize(2);
        OutboxEvent event = events.get(1);
        assertThat(event.eventType()).isEqualTo("ci.updated");
        assertThat(((Number) event.payload().get("version")).longValue()).isEqualTo(2L);
        List<?> changes = (List<?>) event.payload().get("changes");
        assertThat(changes).hasSize(1);
        assertThat(changes).singleElement()
                .satisfies(change -> assertThat(((Map<?, ?>) change).get("field"))
                        .isEqualTo("attrs.conf_owner"));
        List<?> locks = (List<?>) event.payload().get("locks");
        assertThat(locks).singleElement()
                .isEqualTo(Map.of("code", "owner_id", "action", "add"));
        assertThat(lockMapper.findAttrCodes(created.ciId())).containsExactly("owner_id");
    }

    @Test
    void unsupported_temporal_datetime_is_rejected() {
        assertThatThrownBy(() -> service.write(cmd("agent", attrs("instance_id", "i-1",
                "installed_at", java.time.LocalTime.NOON))))
                .isInstanceOf(CmdbException.class)
                .extracting("code").isEqualTo("CMDB-4220");
    }

    @Test
    void lock_codes_must_be_core_columns_or_declared_attributes() {
        CiWriteResult created = service.write(cmd("manual", attrs("instance_id", "i-1")));

        CmdbException typo = catchCmdb(() -> service.write(cmd("manual", attrs())
                .withLockAttrs(List.of("ownerid"))));
        assertThat(typo.code()).isEqualTo("CMDB-4001");
        assertThat(typo.getMessage()).contains("ownerid");
        assertThat(lockMapper.findAttrCodes(created.ciId())).isEmpty();

        // An inherited attribute of a seeded type is a valid lock code too.
        CiWriteResult pod = service.write(CiWriteCommand.of("manual", "k8s_pod",
                "manual:k8s:pod-n8", "pod-1",
                attrs("pod_uid", "uid-n8", "namespace", "aaa", "kind", "Deployment"))
                .withLockAttrs(List.of("namespace")));
        try {
            assertThat(lockMapper.findAttrCodes(pod.ciId())).containsExactly("namespace");
        } finally {
            deleteCi(pod.ciId());
        }
    }

    // ------------------------------------------------------------------
    // Helpers
    // ------------------------------------------------------------------

    private void deleteCi(UUID ciId) {
        String key = ciId.toString();
        jdbc.update("DELETE FROM outbox_event WHERE aggregate_id = ?", key);
        jdbc.update("DELETE FROM reconcile_conflict WHERE ci_id = CAST(? AS uuid)", key);
        jdbc.update("DELETE FROM ci_attr_version WHERE ci_id = CAST(? AS uuid)", key);
        jdbc.update("DELETE FROM ci_history WHERE ci_id = CAST(? AS uuid)", key);
        jdbc.update("DELETE FROM ci_tag WHERE ci_id = CAST(? AS uuid)", key);
        jdbc.update("DELETE FROM ci_lock WHERE ci_id = CAST(? AS uuid)", key);
        jdbc.update("DELETE FROM ci WHERE id = CAST(? AS uuid)", key);
    }

    private static CiWriteCommand cmd(String source, Map<String, Object> attrs) {
        return cmd(source, KEY, attrs);
    }

    private static CiWriteCommand cmd(String source, String uniqueKey, Map<String, Object> attrs) {
        return CiWriteCommand.of(source, TYPE, uniqueKey, "ecs-1", attrs, Map.of(),
                "tester-" + source, List.of());
    }

    private static Map<String, Object> attrs(Object... keyValues) {
        Map<String, Object> attrs = new LinkedHashMap<>();
        for (int i = 0; i < keyValues.length; i += 2) {
            attrs.put((String) keyValues[i], keyValues[i + 1]);
        }
        return attrs;
    }

    private static Map<String, String> tags(Object... keyValues) {
        Map<String, String> tags = new LinkedHashMap<>();
        for (int i = 0; i < keyValues.length; i += 2) {
            tags.put((String) keyValues[i], (String) keyValues[i + 1]);
        }
        return tags;
    }

    private static CmdbException catchCmdb(org.assertj.core.api.ThrowableAssert.ThrowingCallable action) {
        try {
            action.call();
        } catch (CmdbException e) {
            return e;
        } catch (Throwable t) {
            throw new AssertionError("expected CmdbException but got " + t, t);
        }
        throw new AssertionError("expected CmdbException but nothing was thrown");
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> successDetails(CmdbException exception) {
        assertThat(exception.details()).isInstanceOf(Map.class);
        return (Map<String, Object>) exception.details();
    }

    @SuppressWarnings("unchecked")
    private static Map<String, String> fields(CmdbException exception) {
        assertThat(successDetails(exception).get("fields")).isInstanceOf(Map.class);
        return (Map<String, String>) successDetails(exception).get("fields");
    }
}