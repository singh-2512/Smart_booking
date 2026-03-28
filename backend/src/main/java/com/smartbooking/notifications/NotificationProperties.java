package com.smartbooking.notifications;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/**
 * Notification worker settings under {@code app.notifications} (OUTBOX-04…06).
 *
 * @param provider {@code SMTP} (Mailpit locally) or {@code SES} (AWS)
 * @param from sender address; in AWS a verified SES identity
 * @param smtp SMTP server, used when {@code provider=SMTP}
 * @param pollInterval pause between receive calls
 * @param receiveWait SQS long-poll wait per receive call (0–20 s)
 * @param retryBackoffInitial visibility delay after the first failed attempt; doubles per receive
 * @param retryBackoffMax upper bound for that delay
 * @param deadLetterQueue name of the dead-letter queue, watched for the depth metric
 */
@Validated
@ConfigurationProperties(prefix = "app.notifications")
public record NotificationProperties(
        @NotNull Provider provider,
        @NotBlank String from,
        @NotNull @Valid Smtp smtp,
        @NotNull Duration pollInterval,
        @NotNull Duration receiveWait,
        @NotNull Duration retryBackoffInitial,
        @NotNull Duration retryBackoffMax,
        @NotBlank String deadLetterQueue) {

    public enum Provider {
        SMTP,
        SES
    }

    public record Smtp(String host, @Min(1) @Max(65535) int port, String username, String password,
            boolean startTls) {
    }

    /** Visibility delay before SQS offers a failed message again: doubles per receive, capped. */
    Duration retryDelay(int receiveCount) {
        long initial = retryBackoffInitial.toSeconds();
        long delay = initial * (1L << Math.min(Math.max(receiveCount - 1, 0), 20));
        return Duration.ofSeconds(Math.min(delay, retryBackoffMax.toSeconds()));
    }
}
