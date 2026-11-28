package com.arts.calcengine;

import com.arts.calcengine.api.dto.RetailPriceModifier;
import com.arts.calcengine.api.dto.RetailTransactionResponse;
import com.arts.calcengine.domain.Enums.CalculationBase;
import com.arts.calcengine.domain.Enums.StackabilityPolicy;
import org.junit.jupiter.api.Test;

import java.util.List;

import static com.arts.calcengine.EngineFixture.Promo;
import static com.arts.calcengine.EngineFixture.line;
import static com.arts.calcengine.EngineFixture.lineOf;
import static org.assertj.core.api.Assertions.assertThat;

/** 2. qualification vs. redemption, 3. recurrence and consumption tracking, 4. stackability. */
class PromotionRulesTest {

    // ---- 2. Qualification vs. redemption -------------------------------------------------------

    private EngineFixture spendOnAGivesDiscountOnB() {
        return new EngineFixture().price("A1", "30.00", "21").price("B1", "20.00", "21")
                .promotion(Promo.id("A50-B20").minSpend("50").triggerCategories("A").percent("20")
                        .targetCategories("B"));
    }

    @Test
    void spendOnCategoryARedeemsOnlyOnCategoryB() {
        RetailTransactionResponse r = spendOnAGivesDiscountOnB()
                .preview(line(1, "A1", "A", 2), line(2, "B1", "B", 1));

        assertThat(lineOf(r, 1).appliedModifiers()).isEmpty();
        assertThat(lineOf(r, 1).totalAmount()).isEqualByComparingTo("60.00");
        assertThat(lineOf(r, 2).totalAmount()).isEqualByComparingTo("16.00");
        RetailPriceModifier modifier = lineOf(r, 2).appliedModifiers().get(0);
        assertThat(modifier.promotionId()).isEqualTo("A50-B20");
        assertThat(modifier.amount()).isEqualByComparingTo("4.00");
        assertThat(modifier.triggerLineItemNumbers()).containsExactly(1);
        assertThat(r.totals().totalDiscount()).isEqualByComparingTo("4.00");
    }

    @Test
    void spendBelowThresholdOrOnOtherCategoryDoesNotQualify() {
        RetailTransactionResponse belowThreshold = spendOnAGivesDiscountOnB()
                .preview(line(1, "A1", "A", 1), line(2, "B1", "B", 1));
        RetailTransactionResponse onlyB = spendOnAGivesDiscountOnB().preview(line(1, "B1", "B", 5));

        assertThat(belowThreshold.totals().totalDiscount()).isEqualByComparingTo("0.00");
        assertThat(onlyB.totals().totalDiscount()).isEqualByComparingTo("0.00");
    }

    @Test
    void markedDownItemsCountForQualificationButAreExcludedFromRedemption() {
        RetailTransactionResponse r = new EngineFixture().price("A1", "30.00", "21").price("B1", "20.00", "21")
                .markedDownPrice("B2", "8.00", "21")
                .promotion(Promo.id("BASKET").minSpend("60").percent("20").targetCategories("B").excludeMarkedDown())
                .preview(line(1, "A1", "A", 1), line(2, "B1", "B", 1), line(3, "B2", "B", 2));

        // 30 + 20 + 16 = 66 qualifies thanks to the marked-down line, which itself gets no discount
        assertThat(lineOf(r, 2).totalAmount()).isEqualByComparingTo("16.00");
        assertThat(lineOf(r, 3).appliedModifiers()).isEmpty();
    }

    // ---- 3. Recurrence & consumption tracking ---------------------------------------------------

    @Test
    void repeatableBuyTwoGetOneFreeAppliesTwiceOnSixUnits() {
        RetailTransactionResponse r = new EngineFixture().price("C", "10.00", "21")
                .promotion(Promo.id("B2G1").minQuantity(2).triggerItems("C").freeItem().targetItems("C")
                        .maxRedemptionQuantity(1).repeatable())
                .preview(line(1, "C", "X", 6));

        List<RetailPriceModifier> modifiers = lineOf(r, 1).appliedModifiers();
        assertThat(modifiers).extracting(RetailPriceModifier::applicationIndex).containsExactly(1, 2);
        assertThat(modifiers).allSatisfy(m -> assertThat(m.amount()).isEqualByComparingTo("10.00"));
        assertThat(lineOf(r, 1).totalAmount()).isEqualByComparingTo("40.00");
    }

    @Test
    void repeatableWithSeparateRewardItemAppliesThreeTimesAndHonoursMaxApplications() {
        EngineFixture fx = new EngineFixture().price("C", "10.00", "21").price("GIFT", "3.00", "21");
        fx.promotion(Promo.id("B2G1").minQuantity(2).triggerItems("C").freeItem().targetItems("GIFT")
                .maxRedemptionQuantity(1).repeatable());
        assertThat(fx.preview(line(1, "C", "X", 6), line(2, "GIFT", "X", 5)).totals().totalDiscount())
                .isEqualByComparingTo("9.00");

        EngineFixture capped = new EngineFixture().price("C", "10.00", "21").price("GIFT", "3.00", "21");
        capped.promotion(Promo.id("B2G1").minQuantity(2).triggerItems("C").freeItem().targetItems("GIFT")
                .maxRedemptionQuantity(1).repeatable().maxApplications(2));
        assertThat(capped.preview(line(1, "C", "X", 6), line(2, "GIFT", "X", 5)).totals().totalDiscount())
                .isEqualByComparingTo("6.00");
    }

    @Test
    void oncePerTransactionAppliesOnlyOnce() {
        RetailTransactionResponse r = new EngineFixture().price("C", "10.00", "21")
                .promotion(Promo.id("B2G1").minQuantity(2).triggerItems("C").freeItem().targetItems("C")
                        .maxRedemptionQuantity(1).once())
                .preview(line(1, "C", "X", 6));

        assertThat(lineOf(r, 1).appliedModifiers()).hasSize(1);
        assertThat(r.totals().totalDiscount()).isEqualByComparingTo("10.00");
    }

    @Test
    void unitsConsumedByOneExclusivePromotionDoNotTriggerAnother() {
        EngineFixture fx = new EngineFixture().price("C", "10.00", "21").price("D", "20.00", "21")
                .promotion(Promo.id("B2G1").priority(10).minQuantity(2).triggerItems("C").freeItem()
                        .targetItems("C").maxRedemptionQuantity(1).repeatable()
                        .stackability(StackabilityPolicy.EXCLUSIVE))
                .promotion(Promo.id("C3-D5").priority(5).minQuantity(3).triggerItems("C").fixed("5.00")
                        .targetItems("D").stackability(StackabilityPolicy.EXCLUSIVE));

        // all 6 units of C are consumed by B2G1 (2 x (2 trigger + 1 reward)): nothing left for C3-D5
        RetailTransactionResponse six = fx.preview(line(1, "C", "X", 6), line(2, "D", "X", 1));
        assertThat(lineOf(six, 2).appliedModifiers()).isEmpty();
        assertThat(six.totals().totalDiscount()).isEqualByComparingTo("20.00");

        // with 9 units, B2G1 takes all nine (3 applications) ...
        RetailTransactionResponse nine = fx.preview(line(1, "C", "X", 9), line(2, "D", "X", 1));
        assertThat(nine.totals().totalDiscount()).isEqualByComparingTo("30.00");

        // ... and with 5 units, B2G1 uses 3 and the remaining 2 are too few for C3-D5
        RetailTransactionResponse five = fx.preview(line(1, "C", "X", 5), line(2, "D", "X", 1));
        assertThat(five.totals().totalDiscount()).isEqualByComparingTo("10.00");
    }

    // ---- 4. Stackability --------------------------------------------------------------------------

    private RetailTransactionResponse tenAndTwentyPercent(StackabilityPolicy ten, StackabilityPolicy twenty) {
        return new EngineFixture().price("E", "100.00", "21")
                .promotion(Promo.id("TEN").priority(10).percent("10").targetItems("E").stackability(ten))
                .promotion(Promo.id("TWENTY").priority(5).percent("20").targetItems("E").stackability(twenty))
                .preview(line(1, "E", "X", 1));
    }

    @Test
    void cumulativeCascadeCalculatesOnTheAlreadyDiscountedAmount() {
        RetailTransactionResponse r = tenAndTwentyPercent(StackabilityPolicy.CUMULATIVE_CASCADE,
                StackabilityPolicy.CUMULATIVE_CASCADE);

        List<RetailPriceModifier> modifiers = lineOf(r, 1).appliedModifiers();
        assertThat(modifiers).extracting(RetailPriceModifier::promotionId).containsExactly("TEN", "TWENTY");
        assertThat(modifiers.get(0).amount()).isEqualByComparingTo("10.00");
        assertThat(modifiers.get(1).amount()).isEqualByComparingTo("18.00");
        assertThat(modifiers.get(1).calculationBase()).isEqualTo(CalculationBase.DISCOUNTED_PRICE);
        assertThat(modifiers).extracting(RetailPriceModifier::sequenceNumber).containsExactly(1, 2);
        assertThat(lineOf(r, 1).totalAmount()).isEqualByComparingTo("72.00");
    }

    @Test
    void cumulativeOriginalBaseCalculatesBothOnTheOriginalPrice() {
        RetailTransactionResponse r = tenAndTwentyPercent(StackabilityPolicy.CUMULATIVE_ORIGINAL_BASE,
                StackabilityPolicy.CUMULATIVE_ORIGINAL_BASE);

        List<RetailPriceModifier> modifiers = lineOf(r, 1).appliedModifiers();
        assertThat(modifiers.get(1).amount()).isEqualByComparingTo("20.00");
        assertThat(modifiers.get(1).calculationBase()).isEqualTo(CalculationBase.ORIGINAL_PRICE);
        assertThat(lineOf(r, 1).totalAmount()).isEqualByComparingTo("70.00");
    }

    @Test
    void exclusivePromotionWinsByPriorityAndBlocksOthers() {
        // TEN has the higher priority and is exclusive: TWENTY may not be combined with it
        RetailTransactionResponse exclusiveFirst = tenAndTwentyPercent(StackabilityPolicy.EXCLUSIVE,
                StackabilityPolicy.CUMULATIVE_CASCADE);
        assertThat(lineOf(exclusiveFirst, 1).appliedModifiers()).extracting(RetailPriceModifier::promotionId)
                .containsExactly("TEN");
        assertThat(lineOf(exclusiveFirst, 1).totalAmount()).isEqualByComparingTo("90.00");

        // an exclusive promotion with lower priority cannot join a line that is already discounted
        RetailTransactionResponse exclusiveSecond = tenAndTwentyPercent(StackabilityPolicy.CUMULATIVE_CASCADE,
                StackabilityPolicy.EXCLUSIVE);
        assertThat(lineOf(exclusiveSecond, 1).totalAmount()).isEqualByComparingTo("90.00");
    }

    @Test
    void exclusiveBestDealForCustomerPicksTheLargestDiscount() {
        RetailTransactionResponse r = new EngineFixture().price("E", "100.00", "21")
                .promotion(Promo.id("A-TEN").percent("10").targetItems("E")
                        .stackability(StackabilityPolicy.EXCLUSIVE).bestDeal())
                .promotion(Promo.id("B-TWENTY").percent("20").targetItems("E")
                        .stackability(StackabilityPolicy.EXCLUSIVE).bestDeal())
                .preview(line(1, "E", "X", 1));

        assertThat(lineOf(r, 1).appliedModifiers()).extracting(RetailPriceModifier::promotionId)
                .containsExactly("B-TWENTY");
        assertThat(lineOf(r, 1).totalAmount()).isEqualByComparingTo("80.00");
    }
}
