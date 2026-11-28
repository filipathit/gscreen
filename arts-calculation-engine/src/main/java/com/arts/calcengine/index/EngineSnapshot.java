package com.arts.calcengine.index;

/** One consistent, immutable view of all prices and promotions. A calculation reads exactly one snapshot. */
public record EngineSnapshot(PriceIndex prices, PromotionIndex promotions, long generation) {
    public static final EngineSnapshot EMPTY = new EngineSnapshot(PriceIndex.EMPTY, PromotionIndex.EMPTY, 0);

    public EngineSnapshot withPrices(PriceIndex p) {
        return new EngineSnapshot(p, promotions, generation + 1);
    }

    public EngineSnapshot withPromotions(PromotionIndex p) {
        return new EngineSnapshot(prices, p, generation + 1);
    }
}
