package com.arts.calcengine;

import com.arts.calcengine.api.dto.CalculationRequest.CustomerContext;
import com.arts.calcengine.api.dto.MissedPromotionResult;
import com.arts.calcengine.api.dto.RetailTransactionResponse;
import com.arts.calcengine.domain.Enums.CalculationMode;
import com.arts.calcengine.domain.Enums.MissReason;
import com.arts.calcengine.domain.Enums.RewardType;
import org.junit.jupiter.api.Test;

import java.util.Set;

import static com.arts.calcengine.EngineFixture.Promo;
import static com.arts.calcengine.EngineFixture.line;
import static com.arts.calcengine.EngineFixture.lineOf;
import static org.assertj.core.api.Assertions.assertThat;

/** 5. loyalty points and returns, 6. missed promotions and calculation modes. */
class LoyaltyAndMissedPromotionsTest {

    private EngineFixture loyaltyFixture() {
        return new EngineFixture().price("COFFEE", "5.00", "6").price("BIO-1", "10.00", "6")
                .promotion(Promo.id("BASE").pointsPerEuro("1"))
                .promotion(Promo.id("COFFEE-150").minQuantity(3).triggerItems("COFFEE").bonusPoints(150))
                .promotion(Promo.id("BIO-X2").triggerCategories("BIO").pointsMultiplier("2").targetCategories("BIO"));
    }

    // ---- 5. Loyalty points & return ---------------------------------------------------------------

    @Test
    void basePointsAndBonusPointsAreEarnedWithoutTouchingTotals() {
        RetailTransactionResponse r = loyaltyFixture()
                .preview(line(1, "COFFEE", "KOFFIE", 3), line(2, "BIO-1", "BIO", 1));

        assertThat(r.loyaltySummary().basePointsEarned()).isEqualTo(25);
        assertThat(r.loyaltySummary().bonusPointsEarned()).isEqualTo(160); // 150 coffee + 10 double bio
        assertThat(r.loyaltySummary().totalPointsEarned()).isEqualTo(185);
        assertThat(r.loyaltySummary().pointBreakdown()).extracting("promotionId", "pointsType", "points")
                .containsExactlyInAnyOrder(
                        org.assertj.core.groups.Tuple.tuple("BASE", "BASE", 25),
                        org.assertj.core.groups.Tuple.tuple("COFFEE-150", "BONUS", 150),
                        org.assertj.core.groups.Tuple.tuple("BIO-X2", "BONUS", 10));
        assertThat(lineOf(r, 1).earnedPoints()).isEqualTo(15);
        assertThat(lineOf(r, 2).earnedPoints()).isEqualTo(20);
        assertThat(r.transactionModifiers()).singleElement().satisfies(m -> {
            assertThat(m.rewardType()).isEqualTo(RewardType.LOYALTY_POINTS);
            assertThat(m.pointsAwarded()).isEqualTo(150);
            assertThat(m.triggerLineItemNumbers()).containsExactly(1);
        });
        // points never change money or VAT
        assertThat(r.totals().totalDiscount()).isEqualByComparingTo("0.00");
        assertThat(r.totals().grandTotal()).isEqualByComparingTo("25.00");
        assertThat(r.totals().totalTax()).isEqualByComparingTo("1.42");
    }

    @Test
    void bonusPointsDisappearWhenRecalculatedAfterAReturn() {
        EngineFixture fx = loyaltyFixture();
        RetailTransactionResponse original = fx.calculate(CalculationMode.CHECKOUT_SETTLEMENT, null,
                line(1, "COFFEE", "KOFFIE", 3), line(2, "BIO-1", "BIO", 1));
        // one coffee is returned: recalculate the remaining order on the same historical context
        RetailTransactionResponse afterReturn = fx.calculate(CalculationMode.CHECKOUT_SETTLEMENT, null,
                line(1, "COFFEE", "KOFFIE", 2), line(2, "BIO-1", "BIO", 1));

        assertThat(original.loyaltySummary().totalPointsEarned()).isEqualTo(185);
        assertThat(afterReturn.loyaltySummary().basePointsEarned()).isEqualTo(20);
        assertThat(afterReturn.loyaltySummary().bonusPointsEarned()).isEqualTo(10);
        assertThat(afterReturn.loyaltySummary().pointBreakdown()).extracting("promotionId")
                .doesNotContain("COFFEE-150");
        // points to book back = difference between both deterministic calculations
        assertThat(original.loyaltySummary().totalPointsEarned() - afterReturn.loyaltySummary().totalPointsEarned())
                .isEqualTo(155);
    }

    @Test
    void basePointsAreCalculatedOnTheNetAmountAfterDiscounts() {
        RetailTransactionResponse r = new EngineFixture().price("E", "100.00", "21")
                .promotion(Promo.id("BASE").pointsPerEuro("1"))
                .promotion(Promo.id("TWENTY").percent("20").targetItems("E"))
                .promotion(Promo.id("FIVE-OFF").minSpend("50").fixed("5.50"))
                .preview(line(1, "E", "X", 1));

        assertThat(r.totals().grandTotal()).isEqualByComparingTo("74.50");
        assertThat(r.loyaltySummary().basePointsEarned()).isEqualTo(74);
    }

    // ---- 6. Missed promotions & modes -------------------------------------------------------------

    private EngineFixture missedFixture() {
        return loyaltyFixture().price("PANTS", "15.00", "21").price("SOCKS", "6.00", "21")
                .promotion(Promo.id("SPEND-50").minSpend("50").fixed("10.00"))
                .promotion(Promo.id("PANTS-SOCKS").minQuantity(2).triggerCategories("PANTS").percent("50")
                        .targetCategories("SOCKS").maxRedemptionQuantity(1))
                .promotion(Promo.id("COUPON").coupon("WELCOME").customer("C1").percent("10")
                        .targetCategories("PANTS"));
    }

    @Test
    void cartPreviewReportsAlmostReachedDiscountsAndPoints() {
        RetailTransactionResponse r = missedFixture().calculate(CalculationMode.CART_PREVIEW,
                new CustomerContext("C1", null, null, Set.of()),
                line(1, "COFFEE", "KOFFIE", 2), line(2, "PANTS", "PANTS", 2));

        assertThat(r.missedPromotions()).extracting(MissedPromotionResult::promotionId)
                .containsExactly("COFFEE-150", "COUPON", "PANTS-SOCKS", "SPEND-50");

        MissedPromotionResult points = missed(r, "COFFEE-150");
        assertThat(points.rewardType()).isEqualTo(RewardType.LOYALTY_POINTS);
        assertThat(points.missReason()).isEqualTo(MissReason.MISSING_QUALIFICATION_QUANTITY);
        assertThat(points.missingQuantity()).isEqualTo(1);
        assertThat(points.potentialPointsPreview()).isEqualTo(150);
        assertThat(points.eligibleRedemptionItemIds()).containsExactly("COFFEE");

        MissedPromotionResult amount = missed(r, "SPEND-50");
        assertThat(amount.rewardType()).isEqualTo(RewardType.DISCOUNT);
        assertThat(amount.missReason()).isEqualTo(MissReason.MISSING_QUALIFICATION_AMOUNT);
        assertThat(amount.missingAmount()).isEqualByComparingTo("10.00");
        assertThat(amount.potentialDiscountPreview()).isEqualByComparingTo("10.00");

        MissedPromotionResult redemption = missed(r, "PANTS-SOCKS");
        assertThat(redemption.missReason()).isEqualTo(MissReason.MISSING_REDEMPTION_ITEM);
        assertThat(redemption.missingQuantity()).isEqualTo(1);
        assertThat(redemption.eligibleCategories()).containsExactly("SOCKS");

        MissedPromotionResult coupon = missed(r, "COUPON");
        assertThat(coupon.missReason()).isEqualTo(MissReason.MISSING_COUPON_CODE);
        assertThat(coupon.potentialDiscountPreview()).isEqualByComparingTo("3.00");
    }

    @Test
    void appliedPromotionsAreNotReportedAsMissed() {
        RetailTransactionResponse r = missedFixture().calculate(CalculationMode.CART_PREVIEW,
                new CustomerContext("C1", null, null, Set.of("WELCOME")),
                line(1, "COFFEE", "KOFFIE", 3), line(2, "PANTS", "PANTS", 2), line(3, "SOCKS", "SOCKS", 1));

        assertThat(r.missedPromotions()).isEmpty();
        assertThat(lineOf(r, 3).totalAmount()).isLessThan(lineOf(r, 3).extendedAmount());
    }

    @Test
    void markedDownRedemptionItemIsReportedAsExcluded() {
        RetailTransactionResponse r = new EngineFixture().price("PANTS", "15.00", "21")
                .markedDownPrice("SOCKS", "4.00", "21")
                .promotion(Promo.id("PANTS-SOCKS").minQuantity(2).triggerCategories("PANTS").percent("50")
                        .targetCategories("SOCKS").excludeMarkedDown())
                .preview(line(1, "PANTS", "PANTS", 2), line(2, "SOCKS", "SOCKS", 1));

        assertThat(r.missedPromotions()).singleElement()
                .satisfies(m -> assertThat(m.missReason()).isEqualTo(MissReason.EXCLUDED_ITEM));
    }

    @Test
    void checkoutSettlementSkipsMissedPromotionsButCalculatesTheSameMoney() {
        EngineFixture fx = missedFixture();
        RetailTransactionResponse preview = fx.calculate(CalculationMode.CART_PREVIEW, null,
                line(1, "COFFEE", "KOFFIE", 2), line(2, "PANTS", "PANTS", 2));
        RetailTransactionResponse checkout = fx.calculate(CalculationMode.CHECKOUT_SETTLEMENT, null,
                line(1, "COFFEE", "KOFFIE", 2), line(2, "PANTS", "PANTS", 2));

        assertThat(preview.missedPromotions()).isNotEmpty();
        assertThat(checkout.missedPromotions()).isEmpty();
        assertThat(checkout.calculationMode()).isEqualTo(CalculationMode.CHECKOUT_SETTLEMENT);
        assertThat(checkout.totals()).isEqualTo(preview.totals());
        assertThat(checkout.loyaltySummary()).isEqualTo(preview.loyaltySummary());
    }

    private static MissedPromotionResult missed(RetailTransactionResponse r, String promotionId) {
        return r.missedPromotions().stream().filter(m -> m.promotionId().equals(promotionId)).findFirst()
                .orElseThrow();
    }
}
