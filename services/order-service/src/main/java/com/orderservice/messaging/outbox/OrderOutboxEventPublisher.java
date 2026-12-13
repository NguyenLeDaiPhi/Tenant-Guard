package com.orderservice.messaging.outbox;

import com.orderservice.platform.entity.OutboxEvent;

public interface OrderOutboxEventPublisher {
    void publish(OutboxEvent event);
}
