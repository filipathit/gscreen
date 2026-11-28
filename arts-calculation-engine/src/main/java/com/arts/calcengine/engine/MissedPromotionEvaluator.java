package com.arts.calcengine.engine;

import com.arts.calcengine.api.dto.MissedPromotionResult;
import com.arts.calcengine.domain.Enums.MissReason;
import com.arts.calcengine.domain.Enums.RewardKind;
import com.arts.calcengine.domain.Money;
import com.arts.calcengine.domain.PromotionDefinition;
import com.arts.calcengine.engine.rule.ItemSelector;
import com.arts.calcengine.engine.rule.PromotionRule;
import com.arts.calcengine.engine.rule.Redemptions;
import com.arts.calcengine.engine.rule.RuleState;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * Upsell / "almost there" detection for discounts and bonus points. Only invoked for CART_PREVIEW;
 * CHECKOUT_SETTLEMENT never reaches this class.
 */
public final class MissedPromotionEvaluator {
    /** An amount threshold counts as "almost reached" from this fraction of the threshold. */
    private static final BigDecimal NEAR_MISS_RATIO = new BigDecimal("0.5");

    public List<MissedPromotionResult> evaluate(EvaluationContext ctx, List<RuleState> states) {
        List<MissedPromotionResult> out = null;
        for (RuleState st : states) {
            if (st.applications > 0) {
                continue;
            }
            MissedPromotionResult r = analyze(ctx, st);
            if (r != null) {
                if (out == null) {
                    out = new ArrayList<>(4);
                }
                out.add(r);
            }
        }
        if (out == null) {
            return List.of();
        }
        out.sort(Comparator.comparing(MissedPromotionResult::promotionId));
        return out;
    }

    private MissedPromotionResult analyze(EvaluationContext ctx, RuleState st) {
        PromotionRule rule = st.rule;
        PromotionDefinition.Qualification q = rule.definition.qualification();
        if (q.customerId() != null && !q.customerId().equals(ctx.customerId)) {
            return null; // someone else's personal promotion
        }
        if (q.customerSegment() != null && !q.customerSegment().equals(ctx.segment)) {
            return null; // not actionable from the cart
        }
        int quantity = 0;
        BigDecimal spend = Money.ZERO;
        boolean consumedElsewhere = false;
        for (int i = 0; i < ctx.n; i++) {
            if (st.eligible[i] && rule.triggerSelector.matches(ctx.itemId[i], ctx.categoryId[i])) {
                quantity += ctx.qty[i];
                spend = spend.add(ctx.extended[i]);
                consumedElsewhere |= rule.exclusive && !rule.points && ctx.sharedDiscountLedger.qty[i] > 0;
            }
        }
        if (rule.minQuantity != null && quantity < rule.minQuantity) {
            return quantity == 0 ? null
                    : result(ctx, st, MissReason.MISSING_QUALIFICATION_QUANTITY, rule.minQuantity - quantity, null);
        }
        if (q.minSpendAmount() != null && spend.compareTo(q.minSpendAmount()) < 0) {
            if (spend.signum() <= 0 || spend.compareTo(q.minSpendAmount().multiply(NEAR_MISS_RATIO)) < 0) {
                return null;
            }
            return result(ctx, st, MissReason.MISSING_QUALIFICATION_AMOUNT, null,
                    Money.fin(q.minSpendAmount().subtract(spend)));
        }
        if (q.couponCode() != null && !ctx.coupons.contains(q.couponCode())) {
            return result(ctx, st, MissReason.MISSING_COUPON_CODE, null, null);
        }
        if (consumedElsewhere || !(rule.redemption instanceof Redemptions.LineDiscount line)) {
            return null; // lost a conflict, or nothing the customer can add
        }
        boolean anyTarget = false;
        boolean anyAllowed = false;
        boolean conflict = false;
        for (int i = 0; i < ctx.n; i++) {
            if (st.eligible[i] && line.targets().matches(ctx.itemId[i], ctx.categoryId[i])) {
                anyTarget = true;
                if (!(line.excludeMarkedDown() && ctx.markedDown[i])) {
                    anyAllowed = true;
                    conflict |= ctx.hasDiscount[i];
                }
            }
        }
        if (anyTarget && !anyAllowed) {
            return result(ctx, st, MissReason.EXCLUDED_ITEM, null, null);
        }
        if (conflict) {
            return null;
        }
        Integer maxQty = rule.definition.reward().maxRedemptionQuantity();
        return result(ctx, st, MissReason.MISSING_REDEMPTION_ITEM, anyTarget || maxQty == null ? 1 : maxQty, null);
    }

    private MissedPromotionResult result(EvaluationContext ctx, RuleState st, MissReason reason,
                                         Integer missingQuantity, BigDecimal missingAmount) {
        PromotionRule rule = st.rule;
        ItemSelector targets = rule.targetSelector.isEmpty() ? rule.triggerSelector : rule.targetSelector;
        return new MissedPromotionResult(rule.promotionId, rule.name, rule.description,
                rule.redemption.rewardType(), reason, missingQuantity, missingAmount,
                List.copyOf(targets.itemIds()), List.copyOf(targets.categoryIds()),
                discountPreview(ctx, st, missingAmount), pointsPreview(ctx, st, missingAmount));
    }

    private BigDecimal discountPreview(EvaluationContext ctx, RuleState st, BigDecimal missingAmount) {
        PromotionDefinition.Reward reward = st.rule.definition.reward();
        RewardKind kind = reward.kind();
        if (kind == RewardKind.FIXED_AMOUNT_DISCOUNT) {
            return Money.fin(reward.value());
        }
        if (st.rule.redemption instanceof Redemptions.TransactionDiscount tx) {
            BigDecimal base = missingAmount == null ? Money.ZERO : missingAmount;
            for (int i = 0; i < ctx.n; i++) {
                if (tx.participates(ctx, st, i)) {
                    base = base.add(ctx.net(i));
                }
            }
            return percent(base, reward.value());
        }
        if (st.rule.redemption instanceof Redemptions.LineDiscount line) {
            int quota = reward.maxRedemptionQuantity() != null ? reward.maxRedemptionQuantity()
                    : kind == RewardKind.FREE_ITEM ? 1 : Integer.MAX_VALUE;
            BigDecimal base = Money.ZERO;
            for (int i : ctx.byPriceAsc) {
                if (quota == 0) {
                    break;
                }
                if (!st.eligible[i] || !line.targets().matches(ctx.itemId[i], ctx.categoryId[i])
                        || (line.excludeMarkedDown() && ctx.markedDown[i])) {
                    continue;
                }
                int units = Math.min(quota, ctx.qty[i]);
                base = base.add(ctx.unitPrice[i].multiply(BigDecimal.valueOf(units)));
                if (quota != Integer.MAX_VALUE) {
                    quota -= units;
                }
            }
            if (base.signum() == 0) {
                return null; // reward item not in the basket: price unknown
            }
            return kind == RewardKind.FREE_ITEM ? Money.fin(base) : percent(base, reward.value());
        }
        return null;
    }

    private Integer pointsPreview(EvaluationContext ctx, RuleState st, BigDecimal missingAmount) {
        PromotionDefinition.Reward reward = st.rule.definition.reward();
        switch (reward.kind()) {
            case POINTS_FIXED:
                return reward.points();
            case POINTS_MULTIPLIER: {
                int base = 0;
                for (int i = 0; i < ctx.n; i++) {
                    if (st.eligible[i] && st.rule.targetSelector.matches(ctx.itemId[i], ctx.categoryId[i])) {
                        base += ctx.basePoints[i];
                    }
                }
                return BigDecimal.valueOf(base).multiply(reward.value().subtract(BigDecimal.ONE))
                        .setScale(0, RoundingMode.FLOOR).intValue();
            }
            case POINTS_PER_AMOUNT: {
                BigDecimal net = missingAmount == null ? Money.ZERO : missingAmount;
                for (int i = 0; i < ctx.n; i++) {
                    if (st.eligible[i] && st.rule.targetSelector.matches(ctx.itemId[i], ctx.categoryId[i])) {
                        net = net.add(ctx.net(i));
                    }
                }
                return net.multiply(reward.value()).setScale(0, RoundingMode.FLOOR).intValue();
            }
            default:
                return null;
        }
    }

    private static BigDecimal percent(BigDecimal base, BigDecimal pct) {
        return Money.fin(base.multiply(pct).divide(Money.HUNDRED, Money.CALC_SCALE, Money.ROUNDING));
    }
}
