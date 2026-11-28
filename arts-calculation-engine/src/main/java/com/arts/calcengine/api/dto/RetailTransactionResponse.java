package com.arts.calcengine.api.dto;

import com.arts.calcengine.domain.Enums.CalculationMode;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;

public record RetailTransactionResponse(String transactionId, Instant transactionTimestamp, String currency,
                                        CalculationMode calculationMode, double processingTimeMs,
                                        List<LineItemResult> lineItems,
                                        List<RetailPriceModifier> transactionModifiers,
                                        LoyaltySummary loyaltySummary,
                                        List<MissedPromotionResult> missedPromotions,
                                        List<TaxSummary> taxSummaries, Totals totals) {

    public RetailTransactionResponse withProcessingTimeMs(double ms) {
        return new RetailTransactionResponse(transactionId, transactionTimestamp, currency, calculationMode, ms,
                lineItems, transactionModifiers, loyaltySummary, missedPromotions, taxSummaries, totals);
    }

    /** {@code totalAmount} is the amount due for the line (incl. VAT, after line and basket discounts). */
    public record LineItemResult(int lineItemNumber, String itemId, int quantity, BigDecimal baseUnitPrice,
                                 BigDecimal extendedAmount, BigDecimal taxRate, BigDecimal taxAmount,
                                 BigDecimal totalAmount, int earnedPoints,
                                 List<RetailPriceModifier> appliedModifiers) {
    }

    public record LoyaltySummary(int basePointsEarned, int bonusPointsEarned, int totalPointsEarned,
                                 List<PointBreakdown> pointBreakdown) {
    }

    public record PointBreakdown(String promotionId, String promotionName, String pointsType, int points,
                                 int applications) {
    }

    public record TaxSummary(BigDecimal taxRate, BigDecimal taxableAmount, BigDecimal taxAmount) {
    }

    public record Totals(BigDecimal subTotal, BigDecimal totalDiscount, BigDecimal totalTax,
                         BigDecimal grandTotal) {
    }
}
