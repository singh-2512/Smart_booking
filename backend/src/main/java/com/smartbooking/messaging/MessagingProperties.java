package com.smartbooking.messaging;

import jakarta.validation.constraints.NotBlank;
import java.net.URI;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/**
 * SQS settings under {@code app.messaging} (STACK-13, D-03).
 *
 * @param region AWS region; blank uses the SDK's default region chain ({@code AWS_REGION})
 * @param sqsEndpoint endpoint override for the local emulator (ElasticMQ); empty in AWS
 * @param notificationQueue name of the queue the outbox relay publishes to and the notification consumer reads
 */
@Validated
@ConfigurationProperties(prefix = "app.messaging")
public record MessagingProperties(
        String region,
        URI sqsEndpoint,
        @NotBlank String notificationQueue) {
}
