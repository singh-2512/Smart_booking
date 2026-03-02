package com.smartbooking.config;

/**
 * Which process this JVM is. The API serves HTTP traffic; the worker runs scheduled
 * and queue-driven jobs (outbox relay, notifications, hold expiry). Keeping them as
 * separate processes lets them scale and receive IAM permissions independently.
 */
public enum RuntimeRole {
    API,
    WORKER
}
