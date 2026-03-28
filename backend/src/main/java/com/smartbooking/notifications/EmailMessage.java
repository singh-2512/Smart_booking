package com.smartbooking.notifications;

/** A plain-text email ready to send. */
public record EmailMessage(String to, String subject, String body) {
}
