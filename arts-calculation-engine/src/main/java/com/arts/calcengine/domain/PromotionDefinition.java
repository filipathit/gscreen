package com.arts.calcengine.domain;

import com.arts.calcengine.domain.Enums.ConflictResolution;
import com.arts.calcengine.domain.Enums.RecurrencePolicy;
import com.arts.calcengine.domain.Enums.RewardKind;
import com.arts.calcengine.domain.Enums.StackabilityPolicy;

import java.math.BigDecimal;
import java.util.Collections;
import java.util.Set;
import java.util.TreeSet;

/**
 * Declarative promotion configuration (JSON friendly). It is compiled once, at index-build time,
 * into strategy objects ({@code PromotionRule}) so the hot path needs no interpretation or reflection.
 */
public record PromotionDefinition(String promotionId, String name, String description, Integer priority,
                                  Qualification qualification, Reward reward,
                                  RecurrencePolicy recurrencePolicy, Integer maxApplicationsPerTransaction,
                                  StackabilityPolicy stackabilityPolicy, ConflictResolution conflictResolution) {

    public PromotionDefinition {
        priority = priority == null ? 0 : priority;
        qualification = qualification == null ? Qualification.NONE : qualification;
        recurrencePolicy = recurrencePolicy == null ? RecurrencePolicy.ONCE_PER_TRANSACTION : recurrencePolicy;
        stackabilityPolicy = stackabilityPolicy == null ? StackabilityPolicy.CUMULATIVE_CASCADE : stackabilityPolicy;
        conflictResolution = conflictResolution == null ? ConflictResolution.PRIORITY : conflictResolution;
    }

    /**
     * Trigger side: decides whether (and how often) the basket qualifies.
     * {@code customerId} binds the promotion to one customer (personal coupon or personal offer).
     */
    public record Qualification(BigDecimal minSpendAmount, Integer minQuantity, Set<String> triggerItemIds,
                                Set<String> triggerCategoryIds, String customerSegment, String couponCode,
                                String customerId) {
        public static final Qualification NONE = new Qualification(null, null, null, null, null, null, null);

        public Qualification {
            triggerItemIds = sorted(triggerItemIds);
            triggerCategoryIds = sorted(triggerCategoryIds);
        }
    }

    /** Reward side: decides on which lines and how the reward is applied. */
    public record Reward(RewardKind kind, BigDecimal value, Integer points, Set<String> targetItemIds,
                         Set<String> targetCategoryIds, Integer maxRedemptionQuantity,
                         Boolean excludeMarkedDownItems, Boolean stackableWithDiscounts) {
        public Reward {
            targetItemIds = sorted(targetItemIds);
            targetCategoryIds = sorted(targetCategoryIds);
            excludeMarkedDownItems = excludeMarkedDownItems != null && excludeMarkedDownItems;
            stackableWithDiscounts = stackableWithDiscounts == null || stackableWithDiscounts;
        }
    }

    private static Set<String> sorted(Set<String> s) {
        return s == null || s.isEmpty() ? Collections.emptySortedSet()
                : Collections.unmodifiableSortedSet(new TreeSet<>(s));
    }
}
