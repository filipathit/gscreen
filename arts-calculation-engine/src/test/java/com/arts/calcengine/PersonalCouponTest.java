package com.arts.calcengine;

import com.arts.calcengine.api.dto.CalculationRequest;
import com.arts.calcengine.api.dto.CalculationRequest.CustomerContext;
import com.arts.calcengine.api.dto.CalculationRequest.LineItem;
import com.arts.calcengine.api.dto.IngestionDtos.PromotionBulkItem;
import com.arts.calcengine.api.dto.IngestionDtos.PromotionDelta;
import com.arts.calcengine.api.dto.MissedPromotionResult;
import com.arts.calcengine.api.dto.RetailTransactionResponse;
import com.arts.calcengine.domain.Enums.CalculationMode;
import com.arts.calcengine.domain.Enums.MissReason;
import com.arts.calcengine.index.PromotionIndex;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Set;

import static com.arts.calcengine.EngineFixture.NOW;
import static com.arts.calcengine.EngineFixture.Promo;
import static com.arts.calcengine.EngineFixture.T0;
import static com.arts.calcengine.EngineFixture.line;
import static org.assertj.core.api.Assertions.assertThat;

/** Personal coupons per customer, and the index that keeps millions of them out of the hot path. */
class PersonalCouponTest {

    private EngineFixture fixture() {
        return new EngineFixture().price("A", "30.00", "21").price("B", "10.00", "6")
                .promotion(Promo.id("PC-ANNA").customer("ANNA").coupon("ANNA-5").minSpend("25").fixed("5.00"))
                .promotion(Promo.id("OFFER-ANNA").customer("ANNA").percent("10").targetItems("B"))
                .promotion(Promo.id("PUBLIC").coupon("SPRING").percent("20").targetItems("A"))
                .promotion(Promo.id("ONLY-Z").percent("50").targetItems("Z"));
    }

    private static RetailTransactionResponse basket(EngineFixture fx, String customerId, String... coupons) {
        return fx.calculate(CalculationMode.CART_PREVIEW, new CustomerContext(customerId, null, null, Set.of(coupons)),
                line(1, "A", "CA", 1), line(2, "B", "CB", 1));
    }

    @Test
    void personalCouponNeedsBothTheCustomerAndTheCode() {
        EngineFixture fx = fixture();

        // Anna with her code: coupon (5.00 on the basket) + her personal offer (10% on B)
        RetailTransactionResponse anna = basket(fx, "ANNA", "ANNA-5");
        assertThat(anna.transactionModifiers()).extracting("promotionId").containsExactly("PC-ANNA");
        assertThat(anna.totals().totalDiscount()).isEqualByComparingTo("6.00");
        assertThat(anna.missedPromotions()).isEmpty();

        // somebody else who got hold of the code, and an anonymous basket: nothing
        assertThat(basket(fx, "BOB", "ANNA-5").totals().totalDiscount()).isEqualByComparingTo("0.00");
        assertThat(basket(fx, null, "ANNA-5").totals().totalDiscount()).isEqualByComparingTo("0.00");
        assertThat(basket(fx, "BOB", "ANNA-5").missedPromotions()).isEmpty();
    }

    @Test
    void customerIsRemindedOfAPersonalCouponThatIsNotInTheBasketYet() {
        RetailTransactionResponse r = basket(fixture(), "ANNA");

        // the personal offer without code applies automatically, the coupon is reported as missed
        assertThat(r.totals().totalDiscount()).isEqualByComparingTo("1.00");
        assertThat(r.missedPromotions()).singleElement().satisfies(m -> {
            assertThat(m.promotionId()).isEqualTo("PC-ANNA");
            assertThat(m.missReason()).isEqualTo(MissReason.MISSING_COUPON_CODE);
            assertThat(m.potentialDiscountPreview()).isEqualByComparingTo("5.00");
        });
    }

    @Test
    void publicCouponAppliesWithTheCodeAndIsNeverAdvertisedWithoutIt() {
        EngineFixture fx = fixture();

        assertThat(basket(fx, "BOB", "SPRING").totals().totalDiscount()).isEqualByComparingTo("6.00");
        assertThat(basket(fx, "BOB").missedPromotions()).isEmpty();
        // ONLY-Z targets an item that is not in the basket: not even a candidate
        assertThat(basket(fx, "BOB")).satisfies(r -> assertThat(r.missedPromotions())
                .extracting(MissedPromotionResult::promotionId).doesNotContain("ONLY-Z"));
    }

    @Test
    void redeemedCouponIsWithdrawnByDeltaButHistoricRecalculationStillSeesIt() {
        EngineFixture fx = fixture();
        Instant redeemedAt = NOW.minus(Duration.ofHours(2));
        fx.promotions.applyDeltas(List.of(new PromotionDelta(Promo.id("PC-ANNA").build(), redeemedAt, null,
                redeemedAt, true)));

        // new basket one hour ago: coupon is gone
        assertThat(basket(fx, "ANNA", "ANNA-5").transactionModifiers()).isEmpty();

        // recalculation of the order in which it was redeemed (priced before the withdrawal): still applied
        Instant original = redeemedAt.minus(Duration.ofMinutes(5));
        RetailTransactionResponse recalculated = fx.service.calculate(new CalculationRequest("TX-OLD", original,
                null, "EUR", CalculationMode.CHECKOUT_SETTLEMENT,
                new CustomerContext("ANNA", null, null, Set.of("ANNA-5")),
                List.of(new LineItem(1, "A", "CA", 1, null), new LineItem(2, "B", "CB", 1, null))));
        assertThat(recalculated.transactionModifiers()).extracting("promotionId").containsExactly("PC-ANNA");
    }

    /**
     * Scale: by default 200,000 personal coupons; run with {@code -Dscale.promotions=5000000} (and enough
     * heap, e.g. {@code -DargLine=-Xmx12g}) for the full-size measurement.
     */
    @Test
    void millionsOfPersonalCouponsDoNotSlowDownCalculationsOrDeltas() {
        int total = Integer.getInteger("scale.promotions", 200_000);
        int chunk = 500_000;
        EngineFixture fx = new EngineFixture();
        fx.storedPromotions.clear();
        for (int i = 0; i < 25; i++) {
            fx.price("ITEM-" + i, (3 + i) + ".49", i % 3 == 0 ? "6" : "21");
        }
        for (int p = 0; p < 50; p++) { // the regular assortment promotions
            Promo promo = Promo.id("GEN-" + p).priority(p % 10);
            switch (p % 4) {
                case 0 -> promo.minQuantity(2).triggerCategories("CAT-" + p % 5).freeItem().maxRedemptionQuantity(1)
                        .repeatable();
                case 1 -> promo.minSpend("20").triggerCategories("CAT-" + p % 5).percent("10")
                        .targetCategories("CAT-" + (p + 1) % 5);
                case 2 -> promo.minQuantity(3).triggerCategories("CAT-" + p % 5).bonusPoints(100);
                default -> promo.percent("5").targetItems("ITEM-" + p % 25);
            }
            fx.promotion(promo);
        }
        fx.promotion(Promo.id("BASE").pointsPerEuro("1"));

        long loadStart = System.nanoTime();
        for (int from = 0; from < total; from += chunk) {
            int to = Math.min(total, from + chunk);
            List<PromotionBulkItem> batch = new ArrayList<>(to - from);
            for (int i = from; i < to; i++) {
                // two coupons per customer
                Promo promo = Promo.id("PC-" + i).customer("CUST-" + i / 2).coupon("CODE-" + i).priority(20);
                if (i % 2 == 0) {
                    promo.minSpend("25").fixed("5.00");
                } else {
                    promo.percent("10").targetCategories("CAT-" + i % 5);
                }
                batch.add(new PromotionBulkItem(promo.build(), null, T0, null, null, null));
            }
            assertThat(fx.promotions.bulkLoad(batch, false).applied()).isEqualTo(to - from);
            fx.storedPromotions.clear(); // the fixture store is not under test; keep the heap for the index
        }
        double loadSeconds = (System.nanoTime() - loadStart) / 1e9;
        PromotionIndex index = fx.snapshots.current().promotions();
        assertThat(index.size()).isEqualTo(total + 51);
        assertThat(index.global()).containsExactly("BASE");

        // customer 21 owns PC-42 (basket coupon) and PC-43 (category coupon); only CODE-42 is presented
        CustomerContext customer = new CustomerContext("CUST-21", null, null, Set.of("CODE-42"));
        LineItem[] lines = new LineItem[25];
        for (int i = 0; i < 25; i++) {
            lines[i] = line(i + 1, "ITEM-" + i, "CAT-" + i % 5, 1 + i % 3);
        }
        RetailTransactionResponse response = fx.calculate(CalculationMode.CART_PREVIEW, customer, lines);
        assertThat(response.transactionModifiers()).extracting("promotionId").contains("PC-42");
        assertThat(response.missedPromotions()).filteredOn(m -> m.promotionId().startsWith("PC-"))
                .extracting(MissedPromotionResult::promotionId).containsExactly("PC-43");
        // another customer cannot use the same code
        assertThat(fx.calculate(CalculationMode.CART_PREVIEW, new CustomerContext("CUST-99", null, null,
                Set.of("CODE-42")), lines).transactionModifiers()).extracting("promotionId").doesNotContain("PC-42");

        for (int i = 0; i < 3_000; i++) { // warm-up
            fx.calculate(CalculationMode.CART_PREVIEW, customer, lines);
        }
        long[] latencies = new long[2_000];
        for (int i = 0; i < latencies.length; i++) {
            CustomerContext c = new CustomerContext("CUST-" + i, null, null, Set.of("CODE-" + 2 * i));
            long t0 = System.nanoTime();
            fx.calculate(i % 2 == 0 ? CalculationMode.CART_PREVIEW : CalculationMode.CHECKOUT_SETTLEMENT, c, lines);
            latencies[i] = System.nanoTime() - t0;
        }
        Arrays.sort(latencies);
        long p99 = latencies[(int) (latencies.length * 0.99) - 1];

        // intraday: issue one new coupon and withdraw one, each as a single delta
        long[] deltas = new long[200];
        for (int i = 0; i < deltas.length; i++) {
            PromotionDelta delta = i % 2 == 0
                    ? new PromotionDelta(Promo.id("NEW-" + i).customer("CUST-21").coupon("NEW-CODE-" + i)
                            .fixed("1.00").build(), NOW.minus(Duration.ofHours(3)), null, T0, null)
                    : new PromotionDelta(Promo.id("PC-" + (1000 + i)).build(), NOW.minus(Duration.ofHours(3)), null,
                            T0, true);
            long t0 = System.nanoTime();
            assertThat(fx.promotions.applyDeltas(List.of(delta)).applied()).isEqualTo(1);
            deltas[i] = System.nanoTime() - t0;
            fx.storedPromotions.clear();
        }
        Arrays.sort(deltas);
        long deltaP99 = deltas[(int) (deltas.length * 0.99) - 1];

        System.gc();
        long heapMb = (Runtime.getRuntime().totalMemory() - Runtime.getRuntime().freeMemory()) >> 20;
        System.out.printf("[SCALE] %,d personal coupons: load %.1f s, heap %,d MB, calculation p50=%.3f ms "
                        + "p99=%.3f ms, single delta p50=%.3f ms p99=%.3f ms%n", total, loadSeconds, heapMb,
                latencies[latencies.length / 2] / 1e6, p99 / 1e6, deltas[deltas.length / 2] / 1e6, deltaP99 / 1e6);

        assertThat(p99).as("calculation p99 (ns)").isLessThan(300_000_000L);
        assertThat(deltaP99).as("single delta p99 (ns)").isLessThan(300_000_000L);
        // the freshly issued coupon is live for the customer
        assertThat(fx.calculate(CalculationMode.CART_PREVIEW, new CustomerContext("CUST-21", null, null,
                Set.of("NEW-CODE-0")), lines).transactionModifiers()).extracting("promotionId").contains("NEW-0");
    }
}
