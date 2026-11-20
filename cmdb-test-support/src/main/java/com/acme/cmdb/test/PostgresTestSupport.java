package com.acme.cmdb.test;

import io.zonky.test.db.postgres.embedded.EmbeddedPostgres;
import org.flywaydb.core.Flyway;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

import javax.sql.DataSource;
import java.io.IOException;
import java.io.UncheckedIOException;

/**
 * Embedded PostgreSQL harness shared by every module that needs a real
 * database in tests. Docker is not available in this environment, so tests run
 * against a zonky-managed server with the PostgreSQL 16 binaries pinned in the
 * parent POM.
 *
 * <p>The server is started once per JVM and exposed as a plain
 * {@link DataSource}; callers that need Spring's
 * {@code @DynamicPropertySource} can use {@link #jdbcUrl()} and friends.</p>
 */
public final class PostgresTestSupport {

    public static final String USER = "postgres";
    public static final String PASSWORD = "postgres";
    public static final String DATABASE = "postgres";

    /** The Flyway migrations live in the resources-only {@code cmdb-db} module. */
    static final String MIGRATION_LOCATION = "classpath:db/migration";

    private static volatile EmbeddedPostgres postgres;

    private PostgresTestSupport() {

    }

    /**
     * Starts the shared server on first use and returns a data source for the
     * {@code postgres} database.
     */
    public static DataSource start() {
        ensureStarted();
        DriverManagerDataSource dataSource = new DriverManagerDataSource(jdbcUrl(), USER, PASSWORD);
        dataSource.setDriverClassName("org.postgresql.Driver");
        return dataSource;
    }

    public static String jdbcUrl() {
        ensureStarted();
        return postgres.getJdbcUrl(USER, DATABASE);
    }

    public static String username() {
        return USER;
    }

    public static String password() {
        return PASSWORD;
    }

    /**
     * Applies every Flyway migration shipped by {@code cmdb-db}. That module is
     * a compile dependency of this one, so the canonical
     * {@code classpath:db/migration} location is always present - in module
     * tests, in IDE runs and in packaged jars alike.
     */
    public static void flywayMigrate(DataSource dataSource) {
        Flyway.configure()
                .dataSource(dataSource)
                .locations(MIGRATION_LOCATION)
                .load()
                .migrate();
    }

    private static synchronized void ensureStarted() {
        if (postgres != null) {
            return;
        }
        try {
            postgres = EmbeddedPostgres.start();
        } catch (IOException e) {
            throw new UncheckedIOException("Failed to start embedded PostgreSQL", e);
        }
    }
}