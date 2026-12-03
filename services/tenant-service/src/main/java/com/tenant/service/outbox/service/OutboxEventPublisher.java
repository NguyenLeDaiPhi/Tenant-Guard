package com.tenant.service.outbox.service;

import com.tenant.service.outbox.entity.OutboxEvent;

public interface OutboxEventPublisher {

    void publish(OutboxEvent event);
}
