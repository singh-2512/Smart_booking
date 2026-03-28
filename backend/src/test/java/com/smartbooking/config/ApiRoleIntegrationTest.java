package com.smartbooking.config;

import static org.assertj.core.api.Assertions.assertThat;

import com.smartbooking.security.WorkerSecurityConfig;
import com.smartbooking.support.IntegrationTest;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationContext;
import org.springframework.scheduling.annotation.ScheduledAnnotationBeanPostProcessor;
import org.springframework.security.oauth2.jwt.JwtEncoder;

/** The API process serves HTTP and never runs background jobs (STACK-T002). */
class ApiRoleIntegrationTest extends IntegrationTest {

    @Autowired
    ApplicationContext context;

    @Test
    void hasTheApiSurfaceButNoWorkerJobs() {
        assertThat(context.getBeanNamesForType(JwtEncoder.class)).hasSize(1);
        assertThat(context.getBeanNamesForType(WorkerSecurityConfig.class)).isEmpty();
        // No @EnableScheduling in the API: scaling the API out must not multiply background work.
        assertThat(context.getBeanNamesForType(ScheduledAnnotationBeanPostProcessor.class)).isEmpty();
    }
}
