package com.smartbooking.worker;

import com.smartbooking.config.WorkerProcess;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBooleanProperty;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;

/**
 * Turns on {@code @Scheduled} jobs in the worker process only. Integration tests set
 * {@code app.worker.scheduling-enabled=false} and run each job explicitly, so a job never races
 * the assertions of a test that happens to share the database.
 */
@Configuration
@WorkerProcess
@ConditionalOnBooleanProperty(name = "app.worker.scheduling-enabled", matchIfMissing = true)
@EnableScheduling
public class WorkerConfig {
}
