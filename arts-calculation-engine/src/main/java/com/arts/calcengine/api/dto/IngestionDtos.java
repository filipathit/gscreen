package com.arts.calcengine.api.dto;

import com.arts.calcengine.domain.PromotionDefinition;

import java.math.BigDecimal;
import java.time.Instant;

/** Payloads of the ingestion API (also the message contract for a future Kafka/RabbitMQ consumer). */
public final class IngestionDtos {
    private IngestionDtos() {
    }

    public record PriceBulkItem(String itemId, Long version, BigDecimal unitPrice, BigDecimal taxRate,
                                Boolean markedDown, Instant validFrom, Instant validTo, Instant createdAt,
                                Boolean deleted) {
    }

    public record PriceDelta(String itemId, BigDecimal unitPrice, BigDecimal taxRate, Boolean markedDown,
                             Instant effectiveTimestamp, Instant validTo, Instant createdAt, Boolean deleted) {
    }

    public record PromotionBulkItem(PromotionDefinition definition, Long version, Instant validFrom,
                                    Instant validTo, Instant createdAt, Boolean deleted) {
    }

    public record PromotionDelta(PromotionDefinition definition, Instant effectiveTimestamp, Instant validTo,
                                 Instant createdAt, Boolean deleted) {
    }

    public record IngestionResult(int received, int applied, int skipped, long snapshotGeneration) {
    }
}
