package com.arts.calcengine.engine;

import com.arts.calcengine.domain.Money;

import java.math.BigDecimal;

/** Pro-rata distribution with cent-exact reconciliation on the largest line. */
public final class ProRata {
    private ProRata() {
    }

    /**
     * Adds to {@code into} each participant's share of {@code amount}, proportional to its weight
     * (null weight = not participating). Any rounding remainder goes to the largest weight
     * (first one on ties), so the shares always sum to exactly {@code amount}.
     */
    public static void allocate(BigDecimal amount, BigDecimal[] weights, BigDecimal weightSum, BigDecimal[] into) {
        BigDecimal allocated = Money.ZERO;
        int largest = -1;
        for (int i = 0; i < weights.length; i++) {
            BigDecimal w = weights[i];
            if (w == null) {
                continue;
            }
            BigDecimal share = amount.multiply(w).divide(weightSum, Money.FINAL_SCALE, Money.ROUNDING);
            into[i] = into[i].add(share);
            allocated = allocated.add(share);
            if (largest < 0 || w.compareTo(weights[largest]) > 0) {
                largest = i;
            }
        }
        BigDecimal remainder = amount.subtract(allocated);
        if (remainder.signum() != 0 && largest >= 0) {
            into[largest] = into[largest].add(remainder);
        }
    }
}
