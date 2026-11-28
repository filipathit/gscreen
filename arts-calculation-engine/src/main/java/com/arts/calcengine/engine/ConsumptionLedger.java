package com.arts.calcengine.engine;

import com.arts.calcengine.domain.Money;

import java.math.BigDecimal;
import java.util.Arrays;

/**
 * Consumption tracking per order line: how many units and how much value have already been used
 * as trigger or as reward. Mutually exclusive promotions share one ledger so the same article never
 * counts twice; cumulative promotions get a private ledger (they only compete with themselves).
 */
public final class ConsumptionLedger {
    public final int[] qty;
    public final BigDecimal[] amount;
    private final int[] markQty;
    private final BigDecimal[] markAmount;

    public ConsumptionLedger(int n) {
        qty = new int[n];
        amount = new BigDecimal[n];
        Arrays.fill(amount, Money.ZERO);
        markQty = new int[n];
        markAmount = new BigDecimal[n];
    }

    public void mark() {
        System.arraycopy(qty, 0, markQty, 0, qty.length);
        System.arraycopy(amount, 0, markAmount, 0, amount.length);
    }

    public void rollback() {
        System.arraycopy(markQty, 0, qty, 0, qty.length);
        System.arraycopy(markAmount, 0, amount, 0, amount.length);
    }
}
