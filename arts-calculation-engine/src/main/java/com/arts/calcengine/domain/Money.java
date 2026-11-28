package com.arts.calcengine.domain;

import java.math.BigDecimal;
import java.math.RoundingMode;

/** Shared monetary constants; avoids re-creating BigDecimal contexts in the hot path. */
public final class Money {
    public static final int CALC_SCALE = 4;
    public static final int FINAL_SCALE = 2;
    public static final RoundingMode ROUNDING = RoundingMode.HALF_UP;
    public static final BigDecimal HUNDRED = BigDecimal.valueOf(100);
    public static final BigDecimal ZERO = BigDecimal.ZERO.setScale(FINAL_SCALE);

    private Money() {
    }

    public static BigDecimal fin(BigDecimal v) {
        return v.setScale(FINAL_SCALE, ROUNDING);
    }

    /** Canonical representation for stored amounts: at least 2 decimals, no redundant trailing zeros. */
    public static BigDecimal normalize(BigDecimal v) {
        if (v == null) {
            return null;
        }
        BigDecimal s = v.stripTrailingZeros();
        return s.scale() < FINAL_SCALE ? s.setScale(FINAL_SCALE) : s;
    }
}
