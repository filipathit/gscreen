package com.arts.calcengine.engine;

import com.arts.calcengine.domain.Enums.RewardType;
import com.arts.calcengine.engine.rule.PromotionRule;
import com.arts.calcengine.engine.rule.RuleState;

import java.util.Comparator;
import java.util.List;

/**
 * Applies the candidate promotions in a deterministic order:
 * line discounts, basket discounts, base points, bonus points; within a phase by priority (desc),
 * then BEST_DEAL_FOR_CUSTOMER promotions by their stand-alone benefit (desc), then promotionId.
 * Because winners go first, an EXCLUSIVE promotion that loses a conflict finds its lines locked
 * or its trigger units consumed.
 */
public final class PromotionEvaluator {
    /** Upper bound for REPEATABLE promotions without maxApplicationsPerTransaction. */
    static final int SAFETY_CAP = 10_000;

    private static final Comparator<RuleState> ORDER = Comparator
            .comparingInt((RuleState s) -> s.rule.redemption.phase())
            .thenComparing(s -> -s.rule.priority)
            .thenComparing(s -> s.rule.bestDeal ? 0 : 1)
            .thenComparing((a, b) -> b.benefit.compareTo(a.benefit))
            .thenComparing(s -> s.rule.promotionId)
            .thenComparingLong(s -> s.rule.version);

    public void evaluate(EvaluationContext ctx, List<RuleState> states) {
        if (states.isEmpty()) {
            return;
        }
        if (states.size() > 1) {
            for (RuleState st : states) {
                if (st.rule.bestDeal && st.rule.redemption.rewardType() == RewardType.DISCOUNT) {
                    st.benefit = simulate(ctx, st);
                }
            }
            states.sort(ORDER);
        }
        for (int i = 0; i < states.size(); i++) {
            states.get(i).id = i;
        }
        for (RuleState st : states) {
            apply(ctx, st);
        }
    }

    private java.math.BigDecimal simulate(EvaluationContext ctx, RuleState original) {
        EvaluationContext sim = ctx.pristineCopy();
        RuleState st = new RuleState(original.rule, original.eligible);
        apply(sim, st);
        return st.discountTotal;
    }

    private void apply(EvaluationContext ctx, RuleState st) {
        PromotionRule rule = st.rule;
        if (rule.points && !rule.stackableWithDiscounts) {
            for (int i = 0; i < ctx.n; i++) {
                if (ctx.hasDiscount[i] || ctx.txShare[i].signum() != 0) {
                    st.eligible[i] = false;
                }
            }
        }
        st.ledger = !rule.exclusive ? new ConsumptionLedger(ctx.n)
                : rule.points ? ctx.sharedPointsLedger : ctx.sharedDiscountLedger;

        int max = rule.once ? 1 : rule.maxApplications != null ? rule.maxApplications : SAFETY_CAP;
        if (!rule.qualification.consumable() && !rule.redemption.consumesUnits()) {
            max = 1;
        }
        while (st.applications < max && rule.qualification.availableApplications(ctx, st) > 0) {
            st.ledger.mark();
            st.clearTriggerLines();
            rule.qualification.consume(ctx, st);
            if (!rule.redemption.redeem(ctx, st, st.applications + 1)) {
                st.ledger.rollback();
                break;
            }
            st.applications++;
        }
    }
}
