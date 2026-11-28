package com.arts.calcengine.engine.rule;

import com.arts.calcengine.domain.Enums.ConflictResolution;
import com.arts.calcengine.domain.Enums.RecurrencePolicy;
import com.arts.calcengine.domain.Enums.RewardType;
import com.arts.calcengine.domain.Enums.StackabilityPolicy;
import com.arts.calcengine.domain.PromotionDefinition;

/** A promotion version compiled into strategies: qualification (trigger) and redemption (reward). */
public final class PromotionRule {
    public final PromotionDefinition definition;
    public final String promotionId;
    public final long version;
    public final String name;
    public final String description;
    public final int priority;
    public final QualificationCondition qualification;
    public final RedemptionCondition redemption;
    public final ItemSelector triggerSelector;
    public final ItemSelector targetSelector;
    /** Effective minimum trigger quantity (implicit 1 when only trigger items are configured), or null. */
    public final Integer minQuantity;
    public final boolean once;
    public final Integer maxApplications;
    public final boolean exclusive;
    public final boolean bestDeal;
    public final boolean points;
    public final boolean stackableWithDiscounts;

    PromotionRule(PromotionDefinition def, long version, QualificationCondition qualification,
                  RedemptionCondition redemption, ItemSelector triggerSelector, ItemSelector targetSelector,
                  Integer minQuantity) {
        this.definition = def;
        this.promotionId = def.promotionId();
        this.version = version;
        this.name = def.name();
        this.description = def.description() != null ? def.description() : def.name();
        this.priority = def.priority();
        this.qualification = qualification;
        this.redemption = redemption;
        this.triggerSelector = triggerSelector;
        this.targetSelector = targetSelector;
        this.minQuantity = minQuantity;
        this.once = def.recurrencePolicy() == RecurrencePolicy.ONCE_PER_TRANSACTION;
        this.maxApplications = def.maxApplicationsPerTransaction();
        this.exclusive = def.stackabilityPolicy() == StackabilityPolicy.EXCLUSIVE;
        this.bestDeal = def.conflictResolution() == ConflictResolution.BEST_DEAL_FOR_CUSTOMER;
        this.points = redemption != null && redemption.rewardType() == RewardType.LOYALTY_POINTS;
        this.stackableWithDiscounts = def.reward() == null || def.reward().stackableWithDiscounts();
    }
}
