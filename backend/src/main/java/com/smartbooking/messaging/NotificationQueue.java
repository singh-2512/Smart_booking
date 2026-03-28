package com.smartbooking.messaging;

import software.amazon.awssdk.services.sqs.SqsClient;

/**
 * The notification queue's URL, looked up by name on first use and then cached. Resolving lazily
 * keeps worker start-up independent of SQS availability: an unreachable queue shows up as relay
 * retries and metrics instead of a crash loop.
 */
public class NotificationQueue {

    private final SqsClient sqs;
    private final String name;
    private volatile String url;

    public NotificationQueue(SqsClient sqs, String name) {
        this.sqs = sqs;
        this.name = name;
    }

    public String name() {
        return name;
    }

    public String url() {
        String resolved = url;
        if (resolved == null) {
            resolved = sqs.getQueueUrl(request -> request.queueName(name)).queueUrl();
            url = resolved;
        }
        return resolved;
    }
}
