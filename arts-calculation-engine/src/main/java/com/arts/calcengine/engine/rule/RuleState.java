package com.arts.calcengine.engine.rule;

import com.arts.calcengine.domain.Money;
import com.arts.calcengine.engine.ConsumptionLedger;
import com.arts.calcengine.engine.EvaluationContext;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/** Per-calculation evaluation state of one promotion version. */
public final class RuleState {
    public final PromotionRule rule;
    /** Lines whose pricing timestamp falls inside this promotion version's bitemporal window. */
    public final boolean[] eligible;
    public int id;
    public ConsumptionLedger ledger;
    public int applications;
    public boolean txApplied;
    public int pointsAwarded;
    public BigDecimal discountTotal = Money.ZERO;
    public BigDecimal benefit = Money.ZERO;
    private BigDecimal[] ownDiscount;
    private final boolean[] triggerLine;
    private boolean anyTrigger;

    public RuleState(PromotionRule rule, boolean[] eligible) {
        this.rule = rule;
        this.eligible = eligible;
        this.triggerLine = new boolean[eligible.length];
    }

    /** Discount this promotion itself already put on each line (excluded from its own cascade base). */
    public BigDecimal[] ownDiscount(int n) {
        if (ownDiscount == null) {
            ownDiscount = new BigDecimal[n];
            Arrays.fill(ownDiscount, Money.ZERO);
        }
        return ownDiscount;
    }

    public void clearTriggerLines() {
        if (anyTrigger) {
            Arrays.fill(triggerLine, false);
            anyTrigger = false;
        }
    }

    public void addTriggerLine(int i) {
        triggerLine[i] = true;
        anyTrigger = true;
    }

    public List<Integer> triggerLineNumbers(EvaluationContext ctx) {
        if (!anyTrigger) {
            return List.of();
        }
        List<Integer> out = new ArrayList<>(4);
        for (int i = 0; i < triggerLine.length; i++) {
            if (triggerLine[i]) {
                out.add(ctx.lineNumber[i]);
            }
        }
        return out;
    }
}
