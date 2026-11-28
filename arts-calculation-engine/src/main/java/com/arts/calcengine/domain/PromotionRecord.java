package com.arts.calcengine.domain;

import java.time.Instant;

/** Bitemporal version of a promotion definition. */
public record PromotionRecord(String promotionId, long version, PromotionDefinition definition,
                              Instant validFrom, Instant validTo, Instant createdAt, boolean deleted)
        implements BitemporalRecord {

    public PromotionRecord {
        validFrom = Times.millis(validFrom);
        validTo = validTo == null ? Times.OPEN_END : Times.millis(validTo);
        createdAt = Times.millis(createdAt);
    }

    @Override
    public String key() {
        return promotionId;
    }

    public PromotionRecord closedAt(Instant end, long newVersion, Instant created) {
        return new PromotionRecord(promotionId, newVersion, definition, validFrom, end, created, deleted);
    }
}
