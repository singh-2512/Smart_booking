package com.smartbooking.messaging;

import com.smartbooking.config.WorkerProcess;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.util.StringUtils;
import software.amazon.awssdk.auth.credentials.DefaultCredentialsProvider;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.sqs.SqsClient;
import software.amazon.awssdk.services.sqs.SqsClientBuilder;

/**
 * SQS client for the worker. Credentials come from the SDK's default chain: the ECS task role in
 * AWS, the (ignored) dummy keys in {@code .env} locally. Only the worker talks to SQS, so only the
 * worker's IAM role needs SQS permissions (SEC-11).
 */
@Configuration
@WorkerProcess
@EnableConfigurationProperties(MessagingProperties.class)
public class SqsConfig {

    @Bean(destroyMethod = "close")
    SqsClient sqsClient(MessagingProperties properties) {
        SqsClientBuilder builder = SqsClient.builder().credentialsProvider(DefaultCredentialsProvider.builder().build());
        if (StringUtils.hasText(properties.region())) {
            builder.region(Region.of(properties.region()));
        }
        if (properties.sqsEndpoint() != null) {
            builder.endpointOverride(properties.sqsEndpoint());
        }
        return builder.build();
    }

    @Bean
    NotificationQueue notificationQueue(SqsClient sqs, MessagingProperties properties) {
        return new NotificationQueue(sqs, properties.notificationQueue());
    }
}
