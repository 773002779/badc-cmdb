package com.acme.cmdb.support;

import com.acme.cmdb.test.PostgresTestSupport;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/**
 * Base class for tests that need a real PostgreSQL. Docker is not available in
 * this environment, so the embedded (zonky) server started by
 * {@link PostgresTestSupport} is shared by every test class in the container.
 *
 * <p>The {@code test} profile disables bearer-token authentication so the
 * pre-Task-10 API tests keep working; RBAC tests opt back in.</p>
 */
@ActiveProfiles("test")
public abstract class PostgresTestBase {

    @DynamicPropertySource
    static void datasourceProperties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", PostgresTestSupport::jdbcUrl);
        registry.add("spring.datasource.username", PostgresTestSupport::username);
        registry.add("spring.datasource.password", PostgresTestSupport::password);
    }
}