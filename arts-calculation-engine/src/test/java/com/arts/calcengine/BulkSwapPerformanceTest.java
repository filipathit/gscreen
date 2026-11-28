package com.arts.calcengine;

import com.arts.calcengine.api.dto.CalculationRequest;
import com.arts.calcengine.api.dto.CalculationRequest.CustomerContext;
import com.arts.calcengine.api.dto.CalculationRequest.LineItem;
import com.arts.calcengine.api.dto.IngestionDtos.PriceBulkItem;
import com.arts.calcengine.api.dto.IngestionDtos.PromotionBulkItem;
import com.arts.calcengine.api.dto.RetailTransactionResponse;
import com.arts.calcengine.domain.Enums.CalculationMode;
import com.arts.calcengine.domain.Enums.StackabilityPolicy;
import com.arts.calcengine.engine.CalculationService;
import com.arts.calcengine.index.SnapshotHolder;
import com.arts.calcengine.ingestion.PriceIngestionService;
import com.arts.calcengine.ingestion.PromotionIngestionService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import static com.arts.calcengine.EngineFixture.Promo;
import static org.assertj.core.api.Assertions.assertThat;

/**
 * 8. Bulk swap and SLA: while a 50,000-row bulk import (JDBC + shadow index swap) is running, at least
 * 1,000 calculations with 25 lines against 50 active promotions must stay far below 300 ms at p99.
 */
@SpringBootTest
class BulkSwapPerformanceTest {
    private static final int LINES = 25;
    private static final int PROMOTIONS = 50;
    private static final int BULK_ROWS = 50_000;
    private static final int MIN_CALCULATIONS = 1_000;
    private static final int THREADS = 4;
    private static final long SLA_NANOS = TimeUnit.MILLISECONDS.toNanos(300);

    @Autowired
    CalculationService service;
    @Autowired
    PriceIngestionService prices;
    @Autowired
    PromotionIngestionService promotions;
    @Autowired
    SnapshotHolder snapshots;

    private Instant now;
    private Instant from;

    @BeforeEach
    void load() {
        now = Instant.now();
        from = now.minus(Duration.ofDays(6));
        String[] rates = {"6", "12", "21"};
        List<PriceBulkItem> cartPrices = new ArrayList<>();
        for (int i = 0; i < LINES; i++) {
            cartPrices.add(new PriceBulkItem("ITEM-" + i, null, new BigDecimal("3.49").add(BigDecimal.valueOf(i)),
                    new BigDecimal(rates[i % 3]), i % 7 == 0, from, null, null, null));
        }
        prices.bulkLoad(cartPrices, true);

        List<PromotionBulkItem> rules = new ArrayList<>();
        for (int p = 0; p < PROMOTIONS; p++) {
            String cat = "CAT-" + (p % 5);
            String other = "CAT-" + ((p + 1) % 5);
            Promo promo = Promo.id("P-" + p).priority(p % 10);
            switch (p % 10) {
                case 0 -> promo.minQuantity(2).triggerCategories(cat).freeItem().targetCategories(cat)
                        .maxRedemptionQuantity(1).repeatable().stackability(StackabilityPolicy.EXCLUSIVE);
                case 1 -> promo.minSpend("20").triggerCategories(cat).percent("10").targetCategories(other);
                case 2 -> promo.minQuantity(3).triggerCategories(cat).percent("50").targetCategories(other)
                        .maxRedemptionQuantity(1).repeatable().excludeMarkedDown();
                case 3 -> promo.minSpend("100").fixed("5.00");
                case 4 -> promo.percent("5").targetItems("ITEM-" + p % LINES)
                        .stackability(StackabilityPolicy.CUMULATIVE_ORIGINAL_BASE);
                case 5 -> promo.minQuantity(3).triggerCategories(cat).bonusPoints(100).repeatable();
                case 6 -> promo.triggerCategories(cat).pointsMultiplier("2").targetCategories(cat);
                case 7 -> promo.minSpend("5000").percent("15"); // never reached: only a missed promotion
                case 8 -> promo.coupon("NOPE").percent("10").targetCategories(cat);
                default -> promo.minQuantity(40).triggerCategories(cat).bonusPoints(500); // almost reached
            }
            rules.add(new PromotionBulkItem(promo.build(), null, from, null, null, null));
        }
        rules.add(new PromotionBulkItem(Promo.id("BASE").pointsPerEuro("1").build(), null, from, null, null, null));
        promotions.bulkLoad(rules, true);
    }

    private CalculationRequest request(CalculationMode mode, int seed) {
        List<LineItem> lines = new ArrayList<>(LINES);
        for (int i = 0; i < LINES; i++) {
            lines.add(new LineItem(i + 1, "ITEM-" + i, "CAT-" + (i % 5), 1 + (i + seed) % 4, null));
        }
        return new CalculationRequest("TX-" + seed, now, null, "EUR", mode,
                new CustomerContext("C" + seed, "LOYALTY_MEMBER", null, Set.of()), lines);
    }

    @ParameterizedTest
    @EnumSource(CalculationMode.class)
    void calculationsStayWithinSlaDuringConcurrentBulkImport(CalculationMode mode) throws Exception {
        RetailTransactionResponse baseline = service.calculate(request(mode, 0));
        assertThat(baseline.totals().totalDiscount()).isPositive();
        assertThat(baseline.loyaltySummary().bonusPointsEarned()).isPositive();
        assertThat(baseline.missedPromotions().isEmpty()).isEqualTo(mode == CalculationMode.CHECKOUT_SETTLEMENT);
        for (int i = 0; i < 2_000; i++) { // JIT warm-up
            service.calculate(request(mode, i));
        }

        long generationBefore = snapshots.current().generation();
        AtomicBoolean bulkDone = new AtomicBoolean();
        AtomicInteger completed = new AtomicInteger();
        CountDownLatch start = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(THREADS + 1);
        try {
            Future<Integer> bulk = pool.submit(() -> {
                List<PriceBulkItem> batch = new ArrayList<>(BULK_ROWS);
                Instant validFrom = now.minus(Duration.ofMinutes(mode.ordinal() + 1));
                for (int i = 0; i < BULK_ROWS; i++) {
                    batch.add(new PriceBulkItem("BULK-" + i, null, new BigDecimal("9.99"), new BigDecimal("21"),
                            false, validFrom, null, null, null));
                }
                start.await();
                try {
                    return prices.bulkLoad(batch, false).applied();
                } finally {
                    bulkDone.set(true);
                }
            });
            List<Future<long[]>> workers = new ArrayList<>();
            for (int t = 0; t < THREADS; t++) {
                int offset = t;
                workers.add(pool.submit(() -> {
                    long[] latencies = new long[4096];
                    int n = 0;
                    start.await();
                    while (!bulkDone.get() || completed.get() < MIN_CALCULATIONS) {
                        CalculationRequest request = request(mode, offset + n);
                        long t0 = System.nanoTime();
                        RetailTransactionResponse response = service.calculate(request);
                        long elapsed = System.nanoTime() - t0;
                        if (response.lineItems().size() != LINES) {
                            throw new AssertionError("incomplete response");
                        }
                        if (n == latencies.length) {
                            latencies = Arrays.copyOf(latencies, n * 2);
                        }
                        latencies[n++] = elapsed;
                        completed.incrementAndGet();
                    }
                    return Arrays.copyOf(latencies, n);
                }));
            }
            start.countDown();

            assertThat(bulk.get(120, TimeUnit.SECONDS)).isEqualTo(BULK_ROWS);
            long[] all = new long[0];
            for (Future<long[]> worker : workers) {
                long[] part = worker.get(120, TimeUnit.SECONDS);
                int offset = all.length;
                all = Arrays.copyOf(all, offset + part.length);
                System.arraycopy(part, 0, all, offset, part.length);
            }
            Arrays.sort(all);
            long p50 = all[all.length / 2];
            long p99 = all[(int) Math.ceil(all.length * 0.99) - 1];
            long max = all[all.length - 1];
            System.out.printf("[SLA] %s: %d calculations during a %d-row bulk import -> p50=%.3f ms, p99=%.3f ms, "
                            + "max=%.3f ms%n", mode, all.length, BULK_ROWS, p50 / 1e6, p99 / 1e6, max / 1e6);

            assertThat(all.length).isGreaterThanOrEqualTo(MIN_CALCULATIONS);
            assertThat(p99).as("p99 latency in ns").isLessThan(SLA_NANOS);
            // the swap happened, the new prices are live, and results for the cart did not change
            assertThat(snapshots.current().generation()).isGreaterThan(generationBefore);
            assertThat(snapshots.current().prices().itemCount()).isEqualTo(LINES + BULK_ROWS);
            assertThat(service.calculate(request(mode, 0)).withProcessingTimeMs(0))
                    .isEqualTo(baseline.withProcessingTimeMs(0));
        } finally {
            pool.shutdownNow();
        }
    }
}
