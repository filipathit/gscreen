package com.arts.calcengine.engine;

import com.arts.calcengine.api.dto.CalculationRequest;
import com.arts.calcengine.api.dto.MissedPromotionResult;
import com.arts.calcengine.api.dto.RetailPriceModifier;
import com.arts.calcengine.api.dto.RetailTransactionResponse;
import com.arts.calcengine.api.dto.RetailTransactionResponse.LineItemResult;
import com.arts.calcengine.api.dto.RetailTransactionResponse.LoyaltySummary;
import com.arts.calcengine.api.dto.RetailTransactionResponse.PointBreakdown;
import com.arts.calcengine.api.dto.RetailTransactionResponse.TaxSummary;
import com.arts.calcengine.api.dto.RetailTransactionResponse.Totals;
import com.arts.calcengine.domain.Enums.CalculationMode;
import com.arts.calcengine.domain.Money;
import com.arts.calcengine.domain.PriceRecord;
import com.arts.calcengine.engine.CalculationExceptions.PriceNotFoundException;
import com.arts.calcengine.engine.rule.RedemptionCondition;
import com.arts.calcengine.engine.rule.RuleState;
import com.arts.calcengine.index.CompiledPromotion;
import com.arts.calcengine.index.EngineSnapshot;
import com.arts.calcengine.index.PromotionIndex;
import com.arts.calcengine.index.Timeline;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * The calculation pipeline as a pure function of (request, snapshot): no clock, no I/O, no shared
 * mutable state. Identical inputs always give identical output.
 */
public final class CalculationEngine {
    private final PromotionEvaluator promotionEvaluator = new PromotionEvaluator();
    private final MissedPromotionEvaluator missedPromotionEvaluator = new MissedPromotionEvaluator();

    public RetailTransactionResponse calculate(CalculationRequest request, EngineSnapshot snapshot) {
        List<CalculationRequest.LineItem> items = request.lineItems();
        int n = items.size();
        long txTime = request.transactionTimestamp().toEpochMilli();
        long reference = request.calculationReferenceTime() != null
                ? request.calculationReferenceTime().toEpochMilli() : txTime;

        // 1. price resolution per line, at the line's own pricing timestamp
        int[] lineNumber = new int[n];
        String[] itemId = new String[n];
        String[] categoryId = new String[n];
        int[] qty = new int[n];
        BigDecimal[] unitPrice = new BigDecimal[n];
        BigDecimal[] extended = new BigDecimal[n];
        BigDecimal[] taxRate = new BigDecimal[n];
        boolean[] markedDown = new boolean[n];
        long[] pricingTime = new long[n];
        for (int i = 0; i < n; i++) {
            CalculationRequest.LineItem li = items.get(i);
            pricingTime[i] = li.pricingTimestamp() != null ? li.pricingTimestamp().toEpochMilli() : txTime;
            PriceRecord price = snapshot.prices().resolve(li.itemId(), pricingTime[i], reference);
            if (price == null) {
                throw new PriceNotFoundException("No valid price for item '" + li.itemId() + "' at "
                        + Instant.ofEpochMilli(pricingTime[i]));
            }
            lineNumber[i] = li.lineItemNumber() != null ? li.lineItemNumber() : i + 1;
            itemId[i] = li.itemId();
            categoryId[i] = li.categoryId();
            qty[i] = li.quantity();
            unitPrice[i] = price.unitPrice();
            extended[i] = Money.fin(price.unitPrice().multiply(BigDecimal.valueOf(qty[i])));
            taxRate[i] = price.taxRate();
            markedDown[i] = price.markedDown();
        }
        EvaluationContext ctx = EvaluationContext.create(lineNumber, itemId, categoryId, qty, unitPrice, extended,
                taxRate, markedDown, request.customerContext().customerId(), request.customerContext().segment(),
                request.customerContext().couponCodes());

        // 2. qualification, redemption and points
        List<RuleState> states = resolveCandidates(snapshot.promotions(), ctx, pricingTime, reference);
        promotionEvaluator.evaluate(ctx, states);

        // 3. missed promotions: short-circuited for CHECKOUT_SETTLEMENT
        List<MissedPromotionResult> missed = request.calculationMode() == CalculationMode.CART_PREVIEW
                ? missedPromotionEvaluator.evaluate(ctx, states) : List.of();

        // 4. VAT per line (prices include VAT) and aggregation per rate
        List<LineItemResult> lines = new ArrayList<>(n);
        TreeMap<BigDecimal, BigDecimal[]> perRate = new TreeMap<>();
        BigDecimal subTotal = Money.ZERO;
        BigDecimal grandTotal = Money.ZERO;
        BigDecimal totalTax = Money.ZERO;
        int basePoints = 0;
        int bonusPoints = ctx.txBonusPoints;
        for (int i = 0; i < n; i++) {
            BigDecimal total = ctx.net(i);
            BigDecimal rate = taxRate[i];
            BigDecimal tax = total.multiply(rate).divide(Money.HUNDRED.add(rate), Money.FINAL_SCALE, Money.ROUNDING);
            BigDecimal[] bucket = perRate.get(rate);
            if (bucket == null) {
                bucket = new BigDecimal[]{Money.ZERO, Money.ZERO};
                perRate.put(rate, bucket);
            }
            bucket[0] = bucket[0].add(total.subtract(tax));
            bucket[1] = bucket[1].add(tax);
            subTotal = subTotal.add(extended[i]);
            grandTotal = grandTotal.add(total);
            totalTax = totalTax.add(tax);
            basePoints += ctx.basePoints[i];
            bonusPoints += ctx.bonusPoints[i];
            List<RetailPriceModifier> modifiers = ctx.lineModifiers[i];
            lines.add(new LineItemResult(lineNumber[i], itemId[i], qty[i], unitPrice[i], extended[i], rate, tax,
                    total, ctx.basePoints[i] + ctx.bonusPoints[i], modifiers == null ? List.of() : modifiers));
        }
        List<TaxSummary> taxSummaries = new ArrayList<>(perRate.size());
        for (Map.Entry<BigDecimal, BigDecimal[]> e : perRate.entrySet()) {
            taxSummaries.add(new TaxSummary(e.getKey(), e.getValue()[0], e.getValue()[1]));
        }

        List<PointBreakdown> breakdown = new ArrayList<>(2);
        for (RuleState st : states) {
            if (st.pointsAwarded > 0) {
                boolean base = st.rule.redemption.phase() == RedemptionCondition.PHASE_BASE_POINTS;
                breakdown.add(new PointBreakdown(st.rule.promotionId, st.rule.name, base ? "BASE" : "BONUS",
                        st.pointsAwarded, st.applications));
            }
        }
        return new RetailTransactionResponse(request.transactionId(), request.transactionTimestamp(),
                request.currency(), request.calculationMode(), 0d, lines, ctx.txModifiers,
                new LoyaltySummary(basePoints, bonusPoints, basePoints + bonusPoints, breakdown), missed,
                taxSummaries, new Totals(subTotal, subTotal.subtract(grandTotal), totalTax, grandTotal));
    }

    /**
     * Candidate promotions via the index (items and categories in the basket, presented coupon codes,
     * the customer's personal promotions, basket-wide rules), each resolved bitemporally per line:
     * a line only takes part in the promotion version that was valid at that line's pricing timestamp.
     * The work is proportional to the number of candidates, not to the number of promotions that exist.
     */
    private List<RuleState> resolveCandidates(PromotionIndex index, EvaluationContext ctx, long[] pricingTime,
                                              long reference) {
        if (index.size() == 0) {
            return List.of();
        }
        int n = ctx.n;
        ArrayList<String> ids = new ArrayList<>(index.global().length + 16);
        Collections.addAll(ids, index.global());
        for (int i = 0; i < n; i++) {
            boolean newItem = true;
            boolean newCategory = ctx.categoryId[i] != null;
            for (int j = 0; j < i && (newItem || newCategory); j++) {
                newItem &= !ctx.itemId[i].equals(ctx.itemId[j]);
                newCategory &= !ctx.categoryId[i].equals(ctx.categoryId[j]);
            }
            if (newItem) {
                Collections.addAll(ids, index.byItem(ctx.itemId[i]));
            }
            if (newCategory) {
                Collections.addAll(ids, index.byCategory(ctx.categoryId[i]));
            }
        }
        for (String coupon : ctx.coupons) {
            Collections.addAll(ids, index.byCoupon(coupon));
        }
        Collections.addAll(ids, index.byCustomer(ctx.customerId));
        if (ids.isEmpty()) {
            return List.of();
        }
        ids.sort(null); // deterministic order, duplicates adjacent

        List<RuleState> states = new ArrayList<>(ids.size());
        CompiledPromotion[] resolved = new CompiledPromotion[n];
        String previousId = null;
        for (String id : ids) {
            if (id.equals(previousId)) {
                continue;
            }
            previousId = id;
            Timeline<CompiledPromotion> timeline = index.timeline(id);
            boolean any = false;
            for (int i = 0; i < n; i++) {
                resolved[i] = i > 0 && pricingTime[i] == pricingTime[i - 1] ? resolved[i - 1]
                        : timeline.resolve(pricingTime[i], reference);
                any |= resolved[i] != null;
            }
            if (!any) {
                continue;
            }
            for (int i = 0; i < n; i++) {
                CompiledPromotion version = resolved[i];
                if (version == null) {
                    continue;
                }
                boolean first = true;
                for (int j = 0; j < i; j++) {
                    if (resolved[j] == version) {
                        first = false;
                        break;
                    }
                }
                if (first) {
                    boolean[] eligible = new boolean[n];
                    for (int j = i; j < n; j++) {
                        eligible[j] = resolved[j] == version;
                    }
                    states.add(new RuleState(version.rule(), eligible));
                }
            }
        }
        return states;
    }
}
