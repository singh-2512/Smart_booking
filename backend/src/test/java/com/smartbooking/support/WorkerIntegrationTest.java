package com.smartbooking.support;

import com.smartbooking.TestcontainersConfiguration;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;

/**
 * Base class for tests of the worker process ({@code APP_RUNTIME_ROLE=WORKER}) against the same
 * PostgreSQL and Redis containers as the API tests. The worker is started without any JWT key
 * material, as in Compose and AWS, so a worker bean that needed one would fail every test here.
 */
@Import(TestcontainersConfiguration.class)
@ActiveProfiles("test")
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "app.runtime.role=WORKER",
        "app.security.jwt.allow-ephemeral-key=false",
        "app.security.jwt.signing-key="})
public abstract class WorkerIntegrationTest {

    @Autowired
    protected JdbcTemplate jdbcTemplate;
}
