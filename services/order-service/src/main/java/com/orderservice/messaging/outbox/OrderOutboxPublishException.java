package com.orderservice.messaging.outbox;

public class OrderOutboxPublishException extends RuntimeException {

    public OrderOutboxPublishException(String message) {
        super(message);
    }

    public OrderOutboxPublishException(String message, Throwable cause) {
        super(message, cause);
    }
}
