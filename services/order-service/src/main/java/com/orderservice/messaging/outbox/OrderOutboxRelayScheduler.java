package com.orderservice.messaging.outbox;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
@ConditionalOnProperty(name = "order.outbox.relay.enabled", havingValue = "true", matchIfMissing = true)
public class OrderOutboxRelayScheduler {

    private final OrderOutboxRelayWorker relayWorker;

    public OrderOutboxRelayScheduler(OrderOutboxRelayWorker relayWorker) {
        this.relayWorker = relayWorker;
    }

    @Scheduled(fixedDelayString = "${order.outbox.poll-interval-ms:2000}")
    public void pollAndPublish() {
        relayWorker.relayAvailableBatch();
    }
}
