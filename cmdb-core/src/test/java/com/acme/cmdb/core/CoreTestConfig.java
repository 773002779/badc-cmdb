package com.acme.cmdb.core;

import com.acme.cmdb.common.audit.AuditSink;
import com.acme.cmdb.core.app.AuthorityResolver;
import com.acme.cmdb.core.app.CiWriteService;
import com.acme.cmdb.core.app.RelationService;
import com.acme.cmdb.core.app.UniqueKeyBuilder;
import com.acme.cmdb.core.infra.CiAttrVersionMapper;
import com.acme.cmdb.core.infra.CiHistoryMapper;
import com.acme.cmdb.core.infra.CiLockMapper;
import com.acme.cmdb.core.infra.CiMapper;
import com.acme.cmdb.core.infra.CiTagMapper;
import com.acme.cmdb.core.infra.OutboxMapper;
import com.acme.cmdb.core.infra.ReconcileConflictMapper;
import com.acme.cmdb.core.infra.RelationHistoryMapper;
import com.acme.cmdb.core.infra.RelationMapper;
import com.acme.cmdb.model.app.ModelService;
import com.acme.cmdb.model.infra.AttrDefMapper;
import com.acme.cmdb.model.infra.CiTypeMapper;
import com.acme.cmdb.model.infra.RelTypeMapper;
import com.acme.cmdb.test.PostgresTestSupport;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.EnableTransactionManagement;

import javax.sql.DataSource;

/**
 * Lightweight Spring context for the {@code cmdb-core} tests.
 *
 * <p>It wires exactly what the write path needs - the real embedded
 * PostgreSQL/Flyway data source, a real {@link DataSourceTransactionManager},
 * the real mappers, the real {@code ModelService} and the real
 * {@link CiWriteService} - <em>without</em> depending on {@code cmdb-boot}. The
 * transaction proxy is therefore the production one (CGLIB +
 * {@code DataSourceTransactionManager}), which is what makes the rollback test
 * meaningful.</p>
 */
@TestConfiguration
@EnableTransactionManagement(proxyTargetClass = true)
public class CoreTestConfig {

    @Bean
    public DataSource dataSource() {
        DataSource dataSource = PostgresTestSupport.start();
        PostgresTestSupport.flywayMigrate(dataSource);
        return dataSource;
    }

    @Bean
    public NamedParameterJdbcTemplate namedParameterJdbcTemplate(DataSource dataSource) {
        return new NamedParameterJdbcTemplate(dataSource);
    }

    @Bean
    public JdbcTemplate jdbcTemplate(DataSource dataSource) {
        return new JdbcTemplate(dataSource);
    }

    @Bean
    public PlatformTransactionManager transactionManager(DataSource dataSource) {
        return new DataSourceTransactionManager(dataSource);
    }

    @Bean
    public CiTypeMapper ciTypeMapper(NamedParameterJdbcTemplate jdbc) {
        return new CiTypeMapper(jdbc);
    }

    @Bean
    public AttrDefMapper attrDefMapper(NamedParameterJdbcTemplate jdbc) {
        return new AttrDefMapper(jdbc);
    }

    @Bean
    public RelTypeMapper relTypeMapper(NamedParameterJdbcTemplate jdbc) {
        return new RelTypeMapper(jdbc);
    }

    @Bean
    public ModelService modelService(CiTypeMapper ciTypeMapper, AttrDefMapper attrDefMapper,
                                     RelTypeMapper relTypeMapper) {
        return new ModelService(ciTypeMapper, attrDefMapper, relTypeMapper);
    }

    @Bean
    public CiMapper ciMapper(NamedParameterJdbcTemplate jdbc) {
        return new CiMapper(jdbc);
    }

    @Bean
    public CiAttrVersionMapper ciAttrVersionMapper(NamedParameterJdbcTemplate jdbc) {
        return new CiAttrVersionMapper(jdbc);
    }

    @Bean
    public CiHistoryMapper ciHistoryMapper(NamedParameterJdbcTemplate jdbc) {
        return new CiHistoryMapper(jdbc);
    }

    @Bean
    public CiTagMapper ciTagMapper(NamedParameterJdbcTemplate jdbc) {
        return new CiTagMapper(jdbc);
    }

    @Bean
    public CiLockMapper ciLockMapper(NamedParameterJdbcTemplate jdbc) {
        return new CiLockMapper(jdbc);
    }

    @Bean
    public ReconcileConflictMapper reconcileConflictMapper(NamedParameterJdbcTemplate jdbc) {
        return new ReconcileConflictMapper(jdbc);
    }

    @Bean
    public OutboxMapper outboxMapper(NamedParameterJdbcTemplate jdbc) {
        return new OutboxMapper(jdbc);
    }

    @Bean
    public RelationMapper relationMapper(NamedParameterJdbcTemplate jdbc) {
        return new RelationMapper(jdbc);
    }

    @Bean
    public RelationHistoryMapper relationHistoryMapper(NamedParameterJdbcTemplate jdbc) {
        return new RelationHistoryMapper(jdbc);
    }

    @Bean
    public RelationService relationService(ModelService modelService, CiMapper ciMapper,
                                           RelationMapper relationMapper,
                                           RelationHistoryMapper relationHistoryMapper,
                                           OutboxMapper outboxMapper) {
        return new RelationService(modelService, ciMapper, relationMapper, relationHistoryMapper,
                outboxMapper);
    }

    @Bean
    public UniqueKeyBuilder uniqueKeyBuilder() {
        return new UniqueKeyBuilder();
    }

    @Bean
    public AuthorityResolver authorityResolver() {
        return new AuthorityResolver();
    }

    @Bean
    public RecordingAuditSink recordingAuditSink() {
        return new RecordingAuditSink();
    }

    @Bean
    public CiWriteService ciWriteService(ModelService modelService, UniqueKeyBuilder uniqueKeyBuilder,
                                         AuthorityResolver authorityResolver, CiMapper ciMapper,
                                         CiAttrVersionMapper attrVersionMapper,
                                         CiHistoryMapper historyMapper, CiTagMapper tagMapper,
                                         CiLockMapper lockMapper,
                                         ReconcileConflictMapper conflictMapper,
                                         OutboxMapper outboxMapper,
                                         ObjectProvider<AuditSink> auditSinks) {
        return new CiWriteService(modelService, uniqueKeyBuilder, authorityResolver, ciMapper,
                attrVersionMapper, historyMapper, tagMapper, lockMapper, conflictMapper,
                outboxMapper, auditSinks);
    }

    @Bean
    public CoreFixtures coreFixtures(JdbcTemplate jdbc, ModelService modelService) {
        return new CoreFixtures(jdbc, modelService);
    }
}