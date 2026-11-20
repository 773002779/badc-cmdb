package com.acme.cmdb.support;

import com.acme.cmdb.test.PostgresTestSupport;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/**
 * Base class for tests that need a real PostgreSQL. Docker is not available in
 * this environment, so the embedded (zonky) server started by
 * {@link PostgresTestSupport} is shared by every test class in the container.
 */
public abstract class PostgresTestBase {

    @DynamicPropertySource
    static void datasourceProperties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", PostgresTestSupport::jdbcUrl);
        registry.add("spring.datasource.username", PostgresTestSupport::username);
        registry.add("spring.datasource.password", PostgresTestSupport::password);
    }
}