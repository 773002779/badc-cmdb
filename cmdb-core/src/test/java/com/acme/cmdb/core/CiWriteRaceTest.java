package com.acme.cmdb.core;

import com.acme.cmdb.common.audit.AuditSink;
import com.acme.cmdb.common.error.CmdbException;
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
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.context.junit.jupiter.SpringExtension;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.Callable;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Exercises the real {@code CMDB-4091} race (review I4/N4): two threads write
 * the same {@code (type_id, unique_key)} against PostgreSQL. A barrier inside
 * {@code CiMapper.insert} makes both threads complete their existence check
 * before either insert can proceed, so the unique index is what decides -
 * exactly one CI row must exist and exactly one call must fail with
 * {@code CMDB-4091}.
 */
@ExtendWith(SpringExtension.class)
@ContextConfiguration(classes = {CoreTestConfig.class, CiWriteRaceTest.RaceConfig.class})
class CiWriteRaceTest {

    private static final String TYPE = CoreFixtures.TYPE_CODE;
    private static final String KEY = CoreFixtures.HOST_REF;
    private static final CyclicBarrier BARRIER = new CyclicBarrier(2);

    @Autowired
    @Qualifier("raceCiWriteService")
    private CiWriteService service;
    @Autowired
    private CiMapper ciMapper;
    @Autowired
    private CiAttrVersionMapper attrVersionMapper;
    @Autowired
    private CiHistoryMapper historyMapper;
    @Autowired
    private CoreFixtures fixtures;
    @Autowired
    private JdbcTemplate jdbc;

    @BeforeEach
    void setUp() {
        fixtures.reset();
        fixtures.ensureHostType();
        BARRIER.reset();
    }

    @Test
    void concurrent_insert_of_the_same_unique_key_yields_one_row_and_one_4091() throws Exception {
        ExecutorService executor = Executors.newFixedThreadPool(2);
        try {
            Callable<Object> write = () -> {
                try {
                    return service.write(CiWriteCommand.of("cloud_api", TYPE, KEY, "ecs-1",
                            attrs("instance_id", "i-1"), Map.of(), "tester", List.of()));
                } catch (CmdbException e) {
                    return e;
                }
            };
            Future<Object> first = executor.submit(write);
            Future<Object> second = executor.submit(write);

            List<Object> results = List.of(first.get(60, TimeUnit.SECONDS),
                    second.get(60, TimeUnit.SECONDS));

            assertThat(results).filteredOn(CiWriteResult.class::isInstance).singleElement()
                    .satisfies(result -> {
                        CiWriteResult created = (CiWriteResult) result;
                        assertThat(created.created()).isTrue();
                        assertThat(created.version()).isEqualTo(1L);
                    });
            assertThat(results).filteredOn(CmdbException.class::isInstance).singleElement()
                    .satisfies(error -> assertThat(((CmdbException) error).code())
                            .isEqualTo("CMDB-4091"));

            Optional<Ci> stored = ciMapper.findByTypeIdAndUniqueKey(typeId(), KEY);
            assertThat(stored).isPresent();
            Ci ci = stored.orElseThrow();
            assertThat(attrVersionMapper.countByCi(ci.id())).isEqualTo(1);
            assertThat(historyMapper.countByCi(ci.id())).isEqualTo(1);
        } finally {
            executor.shutdownNow();
        }
    }

    private long typeId() {
        Long id = jdbc.queryForObject("SELECT id FROM ci_type WHERE code = ?", Long.class, TYPE);
        if (id == null) {
            throw new IllegalStateException("missing test type " + TYPE);
        }
        return id;
    }

    private static Map<String, Object> attrs(Object... keyValues) {
        Map<String, Object> attrs = new LinkedHashMap<>();
        for (int i = 0; i < keyValues.length; i += 2) {
            attrs.put((String) keyValues[i], keyValues[i + 1]);
        }
        return attrs;
    }

    @TestConfiguration
    static class RaceConfig {

        @Bean
        public CiMapper barrierCiMapper(NamedParameterJdbcTemplate jdbc) {
            return new CiMapper(jdbc) {
                /**
                 * Review N4: the barrier sits between the existence check (which
                 * returns null) and the insert, so neither thread can commit
                 * before the other has checked existence. The outcome is
                 * deterministic: one insert wins, the other hits the unique index.
                 */
                @Override
                public void insert(Ci ci) {
                    try {
                        BARRIER.await(30, TimeUnit.SECONDS);
                    } catch (Exception e) {
                        throw new IllegalStateException("race barrier failed", e);
                    }
                    super.insert(ci);
                }
            };
        }

        @Bean
        public CiWriteService raceCiWriteService(ModelService modelService,
                                                 UniqueKeyBuilder uniqueKeyBuilder,
                                                 AuthorityResolver authorityResolver,
                                                 @Qualifier("barrierCiMapper") CiMapper ciMapper,
                                                 CiAttrVersionMapper attrVersionMapper,
                                                 CiHistoryMapper historyMapper,
                                                 CiTagMapper tagMapper,
                                                 CiLockMapper lockMapper,
                                                 ReconcileConflictMapper conflictMapper,
                                                 OutboxMapper outboxMapper,
                                                 ObjectProvider<AuditSink> auditSinks) {
            return new CiWriteService(modelService, uniqueKeyBuilder, authorityResolver, ciMapper,
                    attrVersionMapper, historyMapper, tagMapper, lockMapper, conflictMapper,
                    outboxMapper, auditSinks);
        }
    }
}