package com.arts.calcengine.index;

import com.arts.calcengine.domain.BitemporalRecord;
import com.arts.calcengine.domain.PromotionRecord;
import com.arts.calcengine.engine.rule.PromotionRule;

import java.time.Instant;

/** A promotion version together with its pre-compiled strategy objects. */
public record CompiledPromotion(PromotionRecord record, PromotionRule rule) implements BitemporalRecord {
    @Override
    public String key() {
        return record.promotionId();
    }

    @Override
    public long version() {
        return record.version();
    }

    @Override
    public Instant validFrom() {
        return record.validFrom();
    }

    @Override
    public Instant validTo() {
        return record.validTo();
    }

    @Override
    public Instant createdAt() {
        return record.createdAt();
    }

    @Override
    public boolean deleted() {
        return record.deleted();
    }
}
