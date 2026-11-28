package com.arts.calcengine.engine.rule;

import com.arts.calcengine.domain.Enums.CalculationBase;
import com.arts.calcengine.domain.Enums.RewardKind;
import com.arts.calcengine.domain.Enums.RewardType;
import com.arts.calcengine.domain.Money;
import com.arts.calcengine.engine.EvaluationContext;
import com.arts.calcengine.engine.ProRata;

import java.math.BigDecimal;
import java.math.RoundingMode;

/** Redemption strategies. */
public final class Redemptions {
    private Redemptions() {
    }

    /**
     * Percentage / fixed amount / free item on specific target lines, cheapest units first.
     * {@code originalBase} = CUMULATIVE_ORIGINAL_BASE; otherwise the already discounted unit amount is used.
     */
    public record LineDiscount(RewardKind kind, BigDecimal value, ItemSelector targets,
                               Integer maxRedemptionQuantity, boolean excludeMarkedDown, boolean originalBase)
            implements RedemptionCondition {

        @Override
        public RewardType rewardType() {
            return RewardType.DISCOUNT;
        }

        @Override
        public int phase() {
            return PHASE_LINE_DISCOUNT;
        }

        @Override
        public boolean consumesUnits() {
            return true;
        }

        /** Whether this promotion may currently discount the line (stackability rules). */
        public boolean lineUsable(EvaluationContext ctx, RuleState st, int i) {
            if (!st.eligible[i] || !targets.matches(ctx.itemId[i], ctx.categoryId[i])) {
                return false;
            }
            if (excludeMarkedDown && ctx.markedDown[i]) {
                return false;
            }
            if (st.rule.exclusive) {
                return !ctx.hasDiscount[i] || ctx.lockOwner[i] == st.id;
            }
            return ctx.lockOwner[i] == -1;
        }

        @Override
        public boolean redeem(EvaluationContext ctx, RuleState st, int applicationIndex) {
            int quota = maxRedemptionQuantity != null ? maxRedemptionQuantity
                    : kind == RewardKind.FREE_ITEM ? 1 : Integer.MAX_VALUE;
            BigDecimal fixedRemaining = kind == RewardKind.FIXED_AMOUNT_DISCOUNT ? value : null;
            boolean any = false;
            for (int i : ctx.byPriceAsc) {
                if (quota == 0 || (fixedRemaining != null && fixedRemaining.signum() <= 0)) {
                    break;
                }
                if (!lineUsable(ctx, st, i)) {
                    continue;
                }
                int available = ctx.qty[i] - st.ledger.qty[i];
                if (available <= 0) {
                    continue;
                }
                int units = Math.min(available, quota);
                BigDecimal own = st.ownDiscount(ctx.n)[i];
                BigDecimal beforeOwn = ctx.current[i].add(own);
                boolean priorDiscount = beforeOwn.compareTo(ctx.extended[i]) != 0;
                BigDecimal unitBase = originalBase ? ctx.unitPrice[i]
                        : beforeOwn.divide(BigDecimal.valueOf(ctx.qty[i]), Money.CALC_SCALE, Money.ROUNDING);
                BigDecimal base = unitBase.multiply(BigDecimal.valueOf(units));
                BigDecimal discount = switch (kind) {
                    case PERCENTAGE_DISCOUNT -> base.multiply(value).divide(Money.HUNDRED, Money.CALC_SCALE, Money.ROUNDING);
                    case FIXED_AMOUNT_DISCOUNT -> base.min(fixedRemaining);
                    default -> base;
                };
                discount = Money.fin(discount).min(ctx.current[i]);
                if (fixedRemaining != null) {
                    fixedRemaining = fixedRemaining.subtract(discount);
                }
                st.ledger.qty[i] += units;
                if (quota != Integer.MAX_VALUE) {
                    quota -= units;
                }
                any = true;
                if (discount.signum() > 0) {
                    ctx.addLineDiscount(i, st, discount, applicationIndex,
                            !originalBase && priorDiscount ? CalculationBase.DISCOUNTED_PRICE
                                    : CalculationBase.ORIGINAL_PRICE);
                }
            }
            return any;
        }
    }

    /** Basket-wide percentage or fixed discount, distributed pro rata over the participating lines. */
    public record TransactionDiscount(RewardKind kind, BigDecimal value, boolean excludeMarkedDown,
                                      boolean originalBase) implements RedemptionCondition {
        @Override
        public RewardType rewardType() {
            return RewardType.DISCOUNT;
        }

        @Override
        public int phase() {
            return PHASE_TRANSACTION_DISCOUNT;
        }

        @Override
        public boolean consumesUnits() {
            return false;
        }

        public boolean participates(EvaluationContext ctx, RuleState st, int i) {
            return st.eligible[i] && ctx.lockOwner[i] == -1 && !(excludeMarkedDown && ctx.markedDown[i]);
        }

        @Override
        public boolean redeem(EvaluationContext ctx, RuleState st, int applicationIndex) {
            if (st.rule.exclusive) {
                if (ctx.txDiscountRuleCount > (st.txApplied ? 1 : 0)) {
                    return false;
                }
            } else if (ctx.txLockOwner != -1) {
                return false;
            }
            BigDecimal[] weights = new BigDecimal[ctx.n];
            BigDecimal netSum = Money.ZERO;
            BigDecimal originalSum = Money.ZERO;
            for (int i = 0; i < ctx.n; i++) {
                if (participates(ctx, st, i)) {
                    BigDecimal net = ctx.net(i);
                    if (net.signum() > 0) {
                        weights[i] = net;
                        netSum = netSum.add(net);
                        originalSum = originalSum.add(ctx.extended[i]);
                    }
                }
            }
            if (netSum.signum() <= 0) {
                return false;
            }
            BigDecimal amount = kind == RewardKind.PERCENTAGE_DISCOUNT
                    ? (originalBase ? originalSum : netSum).multiply(value)
                            .divide(Money.HUNDRED, Money.CALC_SCALE, Money.ROUNDING)
                    : value;
            amount = Money.fin(amount).min(netSum);
            if (amount.signum() <= 0) {
                return false;
            }
            ProRata.allocate(amount, weights, netSum, ctx.txShare);
            ctx.addTransactionDiscount(st, amount, applicationIndex,
                    originalBase || netSum.compareTo(originalSum) == 0 ? CalculationBase.ORIGINAL_PRICE
                            : CalculationBase.DISCOUNTED_PRICE);
            return true;
        }
    }

    /** Base points: {@code rate} points per currency unit of the net line amount after all discounts. */
    public record PointsPerAmount(BigDecimal rate, ItemSelector targets) implements RedemptionCondition {
        @Override
        public RewardType rewardType() {
            return RewardType.LOYALTY_POINTS;
        }

        @Override
        public int phase() {
            return PHASE_BASE_POINTS;
        }

        @Override
        public boolean consumesUnits() {
            return false;
        }

        @Override
        public boolean redeem(EvaluationContext ctx, RuleState st, int applicationIndex) {
            for (int i = 0; i < ctx.n; i++) {
                if (st.eligible[i] && targets.matches(ctx.itemId[i], ctx.categoryId[i])) {
                    int points = ctx.net(i).multiply(rate).setScale(0, RoundingMode.FLOOR).intValue();
                    if (points > 0) {
                        ctx.basePoints[i] += points;
                        ctx.addLinePoints(i, st, points, applicationIndex);
                    }
                }
            }
            return true;
        }
    }

    /** Bonus points: fixed number of points per application (e.g. "buy 3, earn 150 points"). */
    public record PointsFixed(int points) implements RedemptionCondition {
        @Override
        public RewardType rewardType() {
            return RewardType.LOYALTY_POINTS;
        }

        @Override
        public int phase() {
            return PHASE_BONUS_POINTS;
        }

        @Override
        public boolean consumesUnits() {
            return false;
        }

        @Override
        public boolean redeem(EvaluationContext ctx, RuleState st, int applicationIndex) {
            ctx.addTransactionPoints(st, points, applicationIndex);
            return true;
        }
    }

    /** Bonus points: base points of the target lines times {@code multiplier} (2 = double points). */
    public record PointsMultiplier(BigDecimal multiplier, ItemSelector targets) implements RedemptionCondition {
        @Override
        public RewardType rewardType() {
            return RewardType.LOYALTY_POINTS;
        }

        @Override
        public int phase() {
            return PHASE_BONUS_POINTS;
        }

        @Override
        public boolean consumesUnits() {
            return false;
        }

        @Override
        public boolean redeem(EvaluationContext ctx, RuleState st, int applicationIndex) {
            boolean any = false;
            BigDecimal extra = multiplier.subtract(BigDecimal.ONE);
            for (int i = 0; i < ctx.n; i++) {
                if (st.eligible[i] && targets.matches(ctx.itemId[i], ctx.categoryId[i]) && ctx.basePoints[i] > 0) {
                    int points = BigDecimal.valueOf(ctx.basePoints[i]).multiply(extra)
                            .setScale(0, RoundingMode.FLOOR).intValue();
                    if (points > 0) {
                        ctx.bonusPoints[i] += points;
                        ctx.addLinePoints(i, st, points, applicationIndex);
                        any = true;
                    }
                }
            }
            return any;
        }
    }
}
