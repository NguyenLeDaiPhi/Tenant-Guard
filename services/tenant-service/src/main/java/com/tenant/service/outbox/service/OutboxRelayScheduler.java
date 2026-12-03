package com.tenant.service.outbox.service;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
@ConditionalOnProperty(name = "tenant.outbox.relay.enabled", havingValue = "true", matchIfMissing = true)
public class OutboxRelayScheduler {

    private final OutboxRelayWorker relayWorker;

    public OutboxRelayScheduler(OutboxRelayWorker relayWorker) {
        this.relayWorker = relayWorker;
    }

    @Scheduled(fixedDelayString = "${tenant.outbox.poll-interval-ms:2000}")
    public void pollAndPublish() {
        relayWorker.relayAvailableBatch();
    }
}
