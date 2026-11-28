package com.arts.calcengine.engine;

import com.arts.calcengine.api.dto.RetailPriceModifier;
import com.arts.calcengine.domain.Enums.CalculationBase;
import com.arts.calcengine.domain.Enums.RewardType;
import com.arts.calcengine.domain.Money;
import com.arts.calcengine.engine.rule.PromotionRule;
import com.arts.calcengine.engine.rule.RuleState;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Set;

/**
 * Mutable working state of one calculation, stored column-wise in arrays indexed by line position.
 * Created per request, never shared between threads.
 */
public final class EvaluationContext {
    // immutable inputs
    public final int n;
    public final int[] lineNumber;
    public final String[] itemId;
    public final String[] categoryId;
    public final int[] qty;
    public final BigDecimal[] unitPrice;
    public final BigDecimal[] extended;
    public final BigDecimal[] taxRate;
    public final boolean[] markedDown;
    public final String customerId;
    public final String segment;
    public final Set<String> coupons;
    /** Line positions ordered by unit price (ties: line position). */
    public final int[] byPriceAsc;
    public final int[] byPriceDesc;

    // mutable state
    /** Line amount after line-level discounts. */
    public final BigDecimal[] current;
    /** Pro-rata share of basket-wide discounts. */
    public final BigDecimal[] txShare;
    public final boolean[] hasDiscount;
    /** State id of the EXCLUSIVE promotion that locked the line, or -1. */
    public final int[] lockOwner;
    public final int[] basePoints;
    public final int[] bonusPoints;
    public final List<RetailPriceModifier>[] lineModifiers;
    public final List<RetailPriceModifier> txModifiers = new ArrayList<>(4);
    public final ConsumptionLedger sharedDiscountLedger;
    public final ConsumptionLedger sharedPointsLedger;
    public int txLockOwner = -1;
    public int txDiscountRuleCount;
    public int txBonusPoints;
    private int sequence;

    @SuppressWarnings("unchecked")
    public EvaluationContext(int[] lineNumber, String[] itemId, String[] categoryId, int[] qty,
                             BigDecimal[] unitPrice, BigDecimal[] extended, BigDecimal[] taxRate,
                             boolean[] markedDown, String customerId, String segment, Set<String> coupons,
                             int[] byPriceAsc, int[] byPriceDesc) {
        this.n = lineNumber.length;
        this.lineNumber = lineNumber;
        this.itemId = itemId;
        this.categoryId = categoryId;
        this.qty = qty;
        this.unitPrice = unitPrice;
        this.extended = extended;
        this.taxRate = taxRate;
        this.markedDown = markedDown;
        this.customerId = customerId;
        this.segment = segment;
        this.coupons = coupons;
        this.byPriceAsc = byPriceAsc;
        this.byPriceDesc = byPriceDesc;
        this.current = extended.clone();
        this.txShare = new BigDecimal[n];
        Arrays.fill(txShare, Money.ZERO);
        this.hasDiscount = new boolean[n];
        this.lockOwner = new int[n];
        Arrays.fill(lockOwner, -1);
        this.basePoints = new int[n];
        this.bonusPoints = new int[n];
        this.lineModifiers = new List[n];
        this.sharedDiscountLedger = new ConsumptionLedger(n);
        this.sharedPointsLedger = new ConsumptionLedger(n);
    }

    public static EvaluationContext create(int[] lineNumber, String[] itemId, String[] categoryId, int[] qty,
                                           BigDecimal[] unitPrice, BigDecimal[] extended, BigDecimal[] taxRate,
                                           boolean[] markedDown, String customerId, String segment, Set<String> coupons) {
        int n = lineNumber.length;
        int[] asc = new int[n];
        for (int i = 0; i < n; i++) {
            asc[i] = i;
        }
        // insertion sort: baskets are small and this avoids boxing
        for (int i = 1; i < n; i++) {
            int v = asc[i];
            int j = i - 1;
            while (j >= 0 && unitPrice[asc[j]].compareTo(unitPrice[v]) > 0) {
                asc[j + 1] = asc[j];
                j--;
            }
            asc[j + 1] = v;
        }
        int[] desc = new int[n];
        for (int i = 0; i < n; i++) {
            desc[i] = asc[n - 1 - i];
        }
        return new EvaluationContext(lineNumber, itemId, categoryId, qty, unitPrice, extended, taxRate,
                markedDown, customerId, segment, coupons, asc, desc);
    }

    /** Fresh context over the same basket; used to simulate the stand-alone benefit of a promotion. */
    public EvaluationContext pristineCopy() {
        return new EvaluationContext(lineNumber, itemId, categoryId, qty, unitPrice, extended, taxRate,
                markedDown, customerId, segment, coupons, byPriceAsc, byPriceDesc);
    }

    /** Amount currently due for a line (after line discounts and basket shares). */
    public BigDecimal net(int i) {
        return current[i].subtract(txShare[i]);
    }

    public void addLineDiscount(int i, RuleState st, BigDecimal amount, int applicationIndex,
                                CalculationBase base) {
        current[i] = current[i].subtract(amount);
        hasDiscount[i] = true;
        if (st.rule.exclusive) {
            lockOwner[i] = st.id;
        }
        st.ownDiscount(n)[i] = st.ownDiscount(n)[i].add(amount);
        st.discountTotal = st.discountTotal.add(amount);
        modifiers(i).add(modifier(st.rule, RewardType.DISCOUNT, amount, null, base, applicationIndex,
                st.triggerLineNumbers(this)));
    }

    public void addTransactionDiscount(RuleState st, BigDecimal amount, int applicationIndex,
                                       CalculationBase base) {
        if (!st.txApplied) {
            st.txApplied = true;
            txDiscountRuleCount++;
        }
        if (st.rule.exclusive) {
            txLockOwner = st.id;
        }
        st.discountTotal = st.discountTotal.add(amount);
        txModifiers.add(modifier(st.rule, RewardType.DISCOUNT, amount, null, base, applicationIndex,
                st.triggerLineNumbers(this)));
    }

    public void addLinePoints(int i, RuleState st, int points, int applicationIndex) {
        st.pointsAwarded += points;
        modifiers(i).add(modifier(st.rule, RewardType.LOYALTY_POINTS, Money.ZERO, points,
                CalculationBase.DISCOUNTED_PRICE, applicationIndex, st.triggerLineNumbers(this)));
    }

    public void addTransactionPoints(RuleState st, int points, int applicationIndex) {
        st.pointsAwarded += points;
        txBonusPoints += points;
        txModifiers.add(modifier(st.rule, RewardType.LOYALTY_POINTS, Money.ZERO, points, null,
                applicationIndex, st.triggerLineNumbers(this)));
    }

    private List<RetailPriceModifier> modifiers(int i) {
        List<RetailPriceModifier> l = lineModifiers[i];
        if (l == null) {
            l = new ArrayList<>(2);
            lineModifiers[i] = l;
        }
        return l;
    }

    private RetailPriceModifier modifier(PromotionRule rule, RewardType type, BigDecimal amount, Integer points,
                                         CalculationBase base, int applicationIndex, List<Integer> triggers) {
        return new RetailPriceModifier(++sequence, rule.promotionId, rule.version, type, rule.description,
                amount, points, base, applicationIndex, triggers);
    }
}
