package com.example.saga.order.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.example.saga.order.domain.OutboxRecord;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.LocalDateTime;

// Owns the one piece of policy every outbox row needs regardless of which event
// triggered it: serialize to JSON (wrapping a failure the same way every time) and
// stamp aggregateId/eventType/payload/createdTime. Mapping a domain entity to its
// specific event DTO stays the caller's job - this factory has no opinion on what
// an OrderCreatedEvent/PaymentProcessedEvent/etc. actually contains.
@Component
public class OutboxRecordFactory {

    private final ObjectMapper objectMapper;
    private final Clock clock;

    @Autowired
    public OutboxRecordFactory(ObjectMapper objectMapper) {
        this(objectMapper, Clock.systemUTC());
    }

    OutboxRecordFactory(ObjectMapper objectMapper, Clock clock) {
        this.objectMapper = objectMapper;
        this.clock = clock;
    }

    public OutboxRecord create(String aggregateId, String eventType, Object event) {
        String payload;
        try {
            payload = objectMapper.writeValueAsString(event);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException(
                    "Failed to serialize " + eventType + " for aggregate " + aggregateId, e);
        }

        return OutboxRecord.builder()
                .aggregateId(aggregateId)
                .eventType(eventType)
                .payload(payload)
                .createdTime(LocalDateTime.now(clock))
                .build();
    }
}
