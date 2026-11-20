package com.acme.cmdb.test;

import io.zonky.test.db.postgres.embedded.EmbeddedPostgres;
import org.flywaydb.core.Flyway;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

import javax.sql.DataSource;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;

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
     * Applies every Flyway migration found for this build. The canonical
     * migration location is {@code cmdb-boot/src/main/resources/db/migration};
     * when the classpath already exposes {@code db/migration} (cmdb-boot tests)
     * that location is used instead.
     */
    public static void flywayMigrate(DataSource dataSource) {
        Flyway.configure()
                .dataSource(dataSource)
                .locations(locations())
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

    static String[] locations() {
        ClassLoader classLoader = Thread.currentThread().getContextClassLoader();
        if (classLoader != null && classLoader.getResource("db/migration") != null) {
            // cmdb-boot tests: the migrations are on the classpath already.
            return new String[]{"classpath:db/migration"};
        }

        Path directory = Paths.get("").toAbsolutePath();
        while (directory != null) {
            Path candidate = directory.resolve("cmdb-boot")
                    .resolve("src").resolve("main").resolve("resources")
                    .resolve("db").resolve("migration");
            if (Files.isDirectory(candidate)) {
                return new String[]{"filesystem:" + candidate.toString().replace('\\', '/')};
            }
            directory = directory.getParent();
        }

        throw new IllegalStateException(
                "No Flyway migration location found: expected classpath:db/migration "
                        + "or cmdb-boot/src/main/resources/db/migration above the working directory");
    }
}