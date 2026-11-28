package com.arts.calcengine.engine.rule;

import com.arts.calcengine.domain.Money;
import com.arts.calcengine.engine.ConsumptionLedger;
import com.arts.calcengine.engine.EvaluationContext;

import java.math.BigDecimal;

/** Qualification strategies. */
public final class Qualifications {
    private Qualifications() {
    }

    public static final QualificationCondition ALWAYS = (ctx, st) -> Integer.MAX_VALUE;

    public record CustomerSegment(String segment) implements QualificationCondition {
        @Override
        public int availableApplications(EvaluationContext ctx, RuleState st) {
            return segment.equals(ctx.segment) ? Integer.MAX_VALUE : 0;
        }
    }

    /** Personal promotion: only for the identified customer. */
    public record CustomerId(String customerId) implements QualificationCondition {
        @Override
        public int availableApplications(EvaluationContext ctx, RuleState st) {
            return customerId.equals(ctx.customerId) ? Integer.MAX_VALUE : 0;
        }
    }

    public record CouponCode(String code) implements QualificationCondition {
        @Override
        public int availableApplications(EvaluationContext ctx, RuleState st) {
            return ctx.coupons.contains(code) ? Integer.MAX_VALUE : 0;
        }
    }

    /** "Buy N units of the trigger items/categories." Consumes the most expensive units first. */
    public record MinQuantity(ItemSelector selector, int quantity) implements QualificationCondition {
        @Override
        public int availableApplications(EvaluationContext ctx, RuleState st) {
            int available = 0;
            ConsumptionLedger ledger = st.ledger;
            for (int i = 0; i < ctx.n; i++) {
                if (st.eligible[i] && selector.matches(ctx.itemId[i], ctx.categoryId[i])) {
                    available += Math.max(0, ctx.qty[i] - ledger.qty[i]);
                }
            }
            return available / quantity;
        }

        @Override
        public void consume(EvaluationContext ctx, RuleState st) {
            int need = quantity;
            ConsumptionLedger ledger = st.ledger;
            for (int i : ctx.byPriceDesc) {
                if (need == 0) {
                    break;
                }
                if (!st.eligible[i] || !selector.matches(ctx.itemId[i], ctx.categoryId[i])) {
                    continue;
                }
                int take = Math.min(need, ctx.qty[i] - ledger.qty[i]);
                if (take > 0) {
                    ledger.qty[i] += take;
                    need -= take;
                    st.addTriggerLine(i);
                }
            }
        }

        @Override
        public boolean consumable() {
            return true;
        }
    }

    /**
     * "Spend at least X on the trigger items/categories" (whole basket when the selector is empty),
     * measured on the original line amounts so items excluded from redemption still count.
     */
    public record MinSpend(ItemSelector selector, BigDecimal amount) implements QualificationCondition {
        @Override
        public int availableApplications(EvaluationContext ctx, RuleState st) {
            BigDecimal available = Money.ZERO;
            for (int i = 0; i < ctx.n; i++) {
                if (st.eligible[i] && selector.matches(ctx.itemId[i], ctx.categoryId[i])) {
                    available = available.add(unconsumed(ctx, st.ledger, i));
                }
            }
            if (available.compareTo(amount) < 0) {
                return 0;
            }
            if (amount.signum() <= 0) {
                return Integer.MAX_VALUE;
            }
            BigDecimal times = available.divideToIntegralValue(amount);
            return times.compareTo(BigDecimal.valueOf(Integer.MAX_VALUE)) >= 0 ? Integer.MAX_VALUE : times.intValue();
        }

        @Override
        public void consume(EvaluationContext ctx, RuleState st) {
            BigDecimal need = amount;
            for (int i = 0; i < ctx.n; i++) {
                if (!st.eligible[i] || !selector.matches(ctx.itemId[i], ctx.categoryId[i])) {
                    continue;
                }
                BigDecimal free = unconsumed(ctx, st.ledger, i);
                if (free.signum() <= 0) {
                    continue;
                }
                st.addTriggerLine(i);
                BigDecimal take = free.min(need);
                st.ledger.amount[i] = st.ledger.amount[i].add(take);
                need = need.subtract(take);
                if (need.signum() <= 0) {
                    break;
                }
            }
        }

        @Override
        public boolean consumable() {
            return amount.signum() > 0;
        }

        private static BigDecimal unconsumed(EvaluationContext ctx, ConsumptionLedger ledger, int i) {
            BigDecimal used = ledger.amount[i];
            if (ledger.qty[i] > 0) {
                used = used.add(ctx.unitPrice[i].multiply(BigDecimal.valueOf(ledger.qty[i])));
            }
            BigDecimal free = ctx.extended[i].subtract(used);
            return free.signum() > 0 ? free : Money.ZERO;
        }
    }

    public record AllOf(QualificationCondition[] conditions) implements QualificationCondition {
        @Override
        public int availableApplications(EvaluationContext ctx, RuleState st) {
            int min = Integer.MAX_VALUE;
            for (QualificationCondition c : conditions) {
                min = Math.min(min, c.availableApplications(ctx, st));
                if (min == 0) {
                    return 0;
                }
            }
            return min;
        }

        @Override
        public void consume(EvaluationContext ctx, RuleState st) {
            for (QualificationCondition c : conditions) {
                c.consume(ctx, st);
            }
        }

        @Override
        public boolean consumable() {
            for (QualificationCondition c : conditions) {
                if (c.consumable()) {
                    return true;
                }
            }
            return false;
        }
    }
}
