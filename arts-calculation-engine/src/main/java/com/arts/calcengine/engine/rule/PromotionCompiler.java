package com.arts.calcengine.engine.rule;

import com.arts.calcengine.domain.Enums.RewardKind;
import com.arts.calcengine.domain.Enums.StackabilityPolicy;
import com.arts.calcengine.domain.PromotionDefinition;
import com.arts.calcengine.domain.PromotionRecord;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;

/** Translates a declarative {@link PromotionDefinition} into strategy objects, once, at index-build time. */
public final class PromotionCompiler {
    private PromotionCompiler() {
    }

    public static PromotionRule compile(PromotionRecord record) {
        PromotionDefinition def = record.definition();
        PromotionDefinition.Qualification q = def.qualification();
        PromotionDefinition.Reward r = def.reward();
        ItemSelector triggers = new ItemSelector(q.triggerItemIds(), q.triggerCategoryIds());
        if (record.deleted() || r == null) {
            return new PromotionRule(def, record.version(), Qualifications.ALWAYS, null, triggers, triggers, null);
        }

        List<QualificationCondition> conditions = new ArrayList<>(4);
        if (q.customerId() != null) {
            conditions.add(new Qualifications.CustomerId(q.customerId()));
        }
        if (q.customerSegment() != null) {
            conditions.add(new Qualifications.CustomerSegment(q.customerSegment()));
        }
        if (q.couponCode() != null) {
            conditions.add(new Qualifications.CouponCode(q.couponCode()));
        }
        Integer minQuantity = q.minQuantity();
        if (minQuantity == null && q.minSpendAmount() == null && !triggers.isEmpty()) {
            minQuantity = 1;
        }
        if (minQuantity != null) {
            conditions.add(new Qualifications.MinQuantity(triggers, minQuantity));
        }
        if (q.minSpendAmount() != null) {
            conditions.add(new Qualifications.MinSpend(triggers, q.minSpendAmount()));
        }
        QualificationCondition qualification = conditions.isEmpty() ? Qualifications.ALWAYS
                : conditions.size() == 1 ? conditions.get(0)
                : new Qualifications.AllOf(conditions.toArray(QualificationCondition[]::new));

        ItemSelector targets = new ItemSelector(r.targetItemIds(), r.targetCategoryIds());
        boolean originalBase = def.stackabilityPolicy() == StackabilityPolicy.CUMULATIVE_ORIGINAL_BASE;
        RedemptionCondition redemption = switch (r.kind()) {
            case PERCENTAGE_DISCOUNT, FIXED_AMOUNT_DISCOUNT -> targets.isEmpty()
                    ? new Redemptions.TransactionDiscount(r.kind(), r.value(), r.excludeMarkedDownItems(), originalBase)
                    : new Redemptions.LineDiscount(r.kind(), r.value(), targets, r.maxRedemptionQuantity(),
                            r.excludeMarkedDownItems(), originalBase);
            case FREE_ITEM -> {
                if (targets.isEmpty()) {
                    targets = triggers;
                }
                yield new Redemptions.LineDiscount(RewardKind.FREE_ITEM, BigDecimal.ZERO, targets,
                        r.maxRedemptionQuantity(), r.excludeMarkedDownItems(), originalBase);
            }
            case POINTS_PER_AMOUNT -> new Redemptions.PointsPerAmount(r.value(), targets);
            case POINTS_FIXED -> new Redemptions.PointsFixed(r.points());
            case POINTS_MULTIPLIER -> new Redemptions.PointsMultiplier(r.value(), targets);
        };
        return new PromotionRule(def, record.version(), qualification, redemption, triggers, targets, minQuantity);
    }
}
