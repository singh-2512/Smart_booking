package com.smartbooking.outbox;

import com.smartbooking.messaging.EventEnvelope;

/** Delivers one outbox event to the broker. Throws if the broker did not accept it. */
@FunctionalInterface
public interface EventPublisher {

    void publish(EventEnvelope event);
}
