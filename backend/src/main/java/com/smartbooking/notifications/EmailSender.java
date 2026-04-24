package com.smartbooking.notifications;

/**
 * Hands an email to the provider. Returns the provider's message id when it has one.
 * Throws if the provider did not accept the message; the caller retries through SQS.
 */
@FunctionalInterface
public interface EmailSender {

    String send(EmailMessage message);
}
