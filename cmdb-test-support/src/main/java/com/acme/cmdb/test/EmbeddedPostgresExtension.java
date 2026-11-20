package com.acme.cmdb.test;

import org.junit.jupiter.api.extension.BeforeAllCallback;
import org.junit.jupiter.api.extension.ExtensionContext;
import org.junit.jupiter.api.extension.ParameterContext;
import org.junit.jupiter.api.extension.ParameterResolver;

import javax.sql.DataSource;

/**
 * JUnit 5 extension that starts the shared embedded PostgreSQL, applies the
 * Flyway migrations once per test class, and injects a {@link DataSource} into
 * test methods and lifecycle methods that declare a parameter of that type.
 *
 * <pre>{@code
 * @ExtendWith(EmbeddedPostgresExtension.class)
 * class MyTest {
 *   @BeforeEach
 *   void setUp(DataSource dataSource) { ... }
 * }
 * }</pre>
 */
public class EmbeddedPostgresExtension implements BeforeAllCallback, ParameterResolver {

    @Override
    public void beforeAll(ExtensionContext context) {
        PostgresTestSupport.flywayMigrate(PostgresTestSupport.start());
    }

    @Override
    public boolean supportsParameter(ParameterContext parameterContext, ExtensionContext extensionContext) {
        return DataSource.class.isAssignableFrom(parameterContext.getParameter().getType());
    }

    @Override
    public Object resolveParameter(ParameterContext parameterContext, ExtensionContext extensionContext) {
        return PostgresTestSupport.start();
    }
}