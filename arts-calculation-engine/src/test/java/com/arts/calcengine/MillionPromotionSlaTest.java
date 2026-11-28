package com.arts.calcengine;

import com.arts.calcengine.api.dto.CalculationRequest;
import com.arts.calcengine.api.dto.CalculationRequest.CustomerContext;
import com.arts.calcengine.api.dto.CalculationRequest.LineItem;
import com.arts.calcengine.api.dto.IngestionDtos.PriceBulkItem;
import com.arts.calcengine.api.dto.IngestionDtos.PromotionBulkItem;
import com.arts.calcengine.api.dto.IngestionDtos.PromotionDelta;
import com.arts.calcengine.api.dto.RetailTransactionResponse;
import com.arts.calcengine.config.StartupInitializer;
import com.arts.calcengine.domain.Enums.CalculationMode;
import com.arts.calcengine.engine.CalculationService;
import com.arts.calcengine.index.EngineSnapshot;
import com.arts.calcengine.index.SnapshotHolder;
import com.arts.calcengine.ingestion.PriceIngestionService;
import com.arts.calcengine.ingestion.PromotionIngestionService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.annotation.DirtiesContext;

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
 * End-to-end SLA test at promotion scale, over the real path: Spring context, JDBC batches into an
 * on-disk H2 database, in-memory index, concurrent calculations while deltas and a bulk import arrive,
 * and a restart (index rebuilt from the database).
 *
 * <p>Runs with 100,000 promotions in the normal suite. Full size:
 * <pre>./mvnw test -Dtest=MillionPromotionSlaTest -DargLine="-Xmx12g -Dsla.promotions=5000000"</pre>
 */
@SpringBootTest(properties = "spring.datasource.url=jdbc:h2:file:./target/sla-db/arts-${random.uuid}")
@DirtiesContext
class MillionPromotionSlaTest {
    private static final int PROMOTIONS = Integer.getInteger("sla.promotions", 100_000);
    private static final int LOAD_CHUNK = 250_000;
    private static final int LINES = 25;
    private static final int GENERAL_PROMOTIONS = 50;
    private static final int THREADS = 4;
    private static final int MIN_CALCULATIONS_PER_MODE = 1_000;
    private static final int CONCURRENT_BULK_ROWS = 50_000;
    private static final int CONCURRENT_DELTAS = 200;
    private static final long SLA_NANOS = TimeUnit.MILLISECONDS.toNanos(300);

    @Autowired
    CalculationService service;
    @Autowired
    PriceIngestionService prices;
    @Autowired
    PromotionIngestionService promotions;
    @Autowired
    SnapshotHolder snapshots;
    @Autowired
    StartupInitializer initializer;
    @Autowired
    JdbcTemplate jdbc;

    private Instant now;
    private Instant from;

    @AfterEach
    void dropDatabaseFiles() {
        jdbc.execute("DROP ALL OBJECTS DELETE FILES");
    }

    @Test
    void calculationsStayWithinSlaWithMillionsOfPromotions() throws Exception {
        now = Instant.now();
        from = now.minus(Duration.ofDays(6));
        long heapBefore = usedHeapMb();

        // ---- load: prices, the regular promotions and N personal coupons, all through JDBC ----
        long t0 = System.nanoTime();
        loadPricesAndGeneralPromotions();
        for (int start = 0; start < PROMOTIONS; start += LOAD_CHUNK) {
            int end = Math.min(PROMOTIONS, start + LOAD_CHUNK);
            List<PromotionBulkItem> batch = new ArrayList<>(end - start);
            for (int i = start; i < end; i++) {
                batch.add(coupon("PC-" + i, i));
            }
            assertThat(promotions.bulkLoad(batch, false).applied()).isEqualTo(end - start);
        }
        double loadSeconds = seconds(t0);
        int expectedPromotions = PROMOTIONS + GENERAL_PROMOTIONS + 1;
        assertThat(snapshots.current().promotions().size()).isEqualTo(expectedPromotions);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM promotion_record", Long.class))
                .isEqualTo((long) expectedPromotions);
        long heapLoaded = usedHeapMb();

        // ---- functional check on the loaded data ----
        RetailTransactionResponse baseline = service.calculate(request(CalculationMode.CART_PREVIEW, 21, true));
        assertThat(baseline.transactionModifiers()).extracting("promotionId").contains("PC-42");
        assertThat(baseline.totals().totalDiscount()).isPositive();
        for (int i = 0; i < 3_000; i++) { // JIT warm-up
            service.calculate(request(CalculationMode.values()[i % 2], i % (PROMOTIONS / 2), i % 3 != 0));
        }

        // ---- SLA phase: calculations in both modes while deltas and a bulk import are applied ----
        AtomicBoolean writerDone = new AtomicBoolean();
        AtomicInteger completed = new AtomicInteger();
        CountDownLatch start = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(THREADS + 1);
        long[][] latencies = new long[2][];
        long[] deltaLatencies;
        double bulkSeconds;
        try {
            Future<long[]> writer = pool.submit(() -> {
                long[] result = new long[CONCURRENT_DELTAS + 1];
                List<PromotionBulkItem> batch = new ArrayList<>(CONCURRENT_BULK_ROWS);
                for (int i = 0; i < CONCURRENT_BULK_ROWS; i++) {
                    batch.add(coupon("PC-BULK-" + i, i));
                }
                start.await();
                try {
                    for (int i = 0; i < CONCURRENT_DELTAS; i++) {
                        if (i == CONCURRENT_DELTAS / 2) {
                            long b0 = System.nanoTime();
                            promotions.bulkLoad(batch, false);
                            result[CONCURRENT_DELTAS] = System.nanoTime() - b0;
                        }
                        // alternately issue a new personal coupon and withdraw an existing one
                        PromotionDelta delta = i % 2 == 0
                                ? new PromotionDelta(coupon("PC-NEW-" + i, i).definition(),
                                        now.minus(Duration.ofHours(1)), null, from, null)
                                : new PromotionDelta(Promo.id("PC-" + (PROMOTIONS - 1 - i)).build(),
                                        now.minus(Duration.ofHours(1)), null, from, true);
                        long d0 = System.nanoTime();
                        promotions.applyDeltas(List.of(delta));
                        result[i] = System.nanoTime() - d0;
                    }
                    return result;
                } finally {
                    writerDone.set(true);
                }
            });
            List<Future<long[][]>> workers = new ArrayList<>();
            for (int t = 0; t < THREADS; t++) {
                int thread = t;
                workers.add(pool.submit(() -> {
                    long[][] own = {new long[4096], new long[4096]};
                    int[] n = new int[2];
                    start.await();
                    for (int i = 0; !writerDone.get() || completed.get() < 2 * MIN_CALCULATIONS_PER_MODE; i++) {
                        int mode = i % 2;
                        int customer = Math.floorMod(thread * 1_000_003 + i * 7919, PROMOTIONS / 2);
                        CalculationRequest request = request(CalculationMode.values()[mode], customer, i % 3 != 0);
                        long c0 = System.nanoTime();
                        RetailTransactionResponse response = service.calculate(request);
                        long elapsed = System.nanoTime() - c0;
                        if (response.lineItems().size() != LINES) {
                            throw new AssertionError("incomplete response");
                        }
                        if (n[mode] == own[mode].length) {
                            own[mode] = Arrays.copyOf(own[mode], n[mode] * 2);
                        }
                        own[mode][n[mode]++] = elapsed;
                        completed.incrementAndGet();
                    }
                    return new long[][]{Arrays.copyOf(own[0], n[0]), Arrays.copyOf(own[1], n[1])};
                }));
            }
            start.countDown();
            long[] writerResult = writer.get(20, TimeUnit.MINUTES);
            bulkSeconds = writerResult[CONCURRENT_DELTAS] / 1e9;
            deltaLatencies = Arrays.copyOf(writerResult, CONCURRENT_DELTAS);
            Arrays.sort(deltaLatencies);
            for (int mode = 0; mode < 2; mode++) {
                long[] all = new long[0];
                for (Future<long[][]> worker : workers) {
                    long[] part = worker.get(20, TimeUnit.MINUTES)[mode];
                    int offset = all.length;
                    all = Arrays.copyOf(all, offset + part.length);
                    System.arraycopy(part, 0, all, offset, part.length);
                }
                Arrays.sort(all);
                latencies[mode] = all;
            }
        } finally {
            pool.shutdownNow();
        }
        long heapAfterLoadPhase = usedHeapMb();

        // ---- restart: throw the index away and rebuild it from the database ----
        RetailTransactionResponse beforeRestart = service.calculate(request(CalculationMode.CART_PREVIEW, 21, true));
        int promotionsBeforeRestart = snapshots.current().promotions().size();
        snapshots.update(s -> EngineSnapshot.EMPTY);
        long r0 = System.nanoTime();
        initializer.run(null);
        double reloadSeconds = seconds(r0);
        assertThat(snapshots.current().promotions().size()).isEqualTo(promotionsBeforeRestart);
        assertThat(service.calculate(request(CalculationMode.CART_PREVIEW, 21, true)).withProcessingTimeMs(0))
                .isEqualTo(beforeRestart.withProcessingTimeMs(0));
        long heapAfterReload = usedHeapMb();

        System.out.printf("[SLA-SCALE] promotions=%,d | load via JDBC %.1f s | index heap %,d MB (%,d MB after "
                        + "concurrent phase, %,d MB after restart) | restart from database %.1f s%n",
                expectedPromotions, loadSeconds, heapLoaded - heapBefore, heapAfterLoadPhase - heapBefore,
                heapAfterReload - heapBefore, reloadSeconds);
        for (int mode = 0; mode < 2; mode++) {
            long[] all = latencies[mode];
            System.out.printf("[SLA-SCALE] %s: %,d calculations during %d deltas + %,d-row bulk -> p50=%.3f ms, "
                            + "p99=%.3f ms, p99.9=%.3f ms, max=%.3f ms%n", CalculationMode.values()[mode], all.length,
                    CONCURRENT_DELTAS, CONCURRENT_BULK_ROWS, ms(all, 0.50), ms(all, 0.99), ms(all, 0.999),
                    all[all.length - 1] / 1e6);
        }
        System.out.printf("[SLA-SCALE] writes during load: delta p50=%.3f ms, p99=%.3f ms, max=%.3f ms | "
                        + "%,d-row bulk %.1f s%n", ms(deltaLatencies, 0.50), ms(deltaLatencies, 0.99),
                deltaLatencies[deltaLatencies.length - 1] / 1e6, CONCURRENT_BULK_ROWS, bulkSeconds);

        for (long[] all : latencies) {
            assertThat(all.length).isGreaterThanOrEqualTo(MIN_CALCULATIONS_PER_MODE);
            assertThat(percentile(all, 0.99)).as("calculation p99 (ns)").isLessThan(SLA_NANOS);
        }
    }

    private void loadPricesAndGeneralPromotions() {
        List<PriceBulkItem> cart = new ArrayList<>();
        String[] rates = {"6", "12", "21"};
        for (int i = 0; i < LINES; i++) {
            cart.add(new PriceBulkItem("ITEM-" + i, null, new BigDecimal("3.49").add(BigDecimal.valueOf(i)),
                    new BigDecimal(rates[i % 3]), i % 7 == 0, from, null, null, null));
        }
        prices.bulkLoad(cart, true);
        List<PromotionBulkItem> rules = new ArrayList<>();
        for (int p = 0; p < GENERAL_PROMOTIONS; p++) {
            String cat = "CAT-" + p % 5;
            Promo promo = Promo.id("GEN-" + p).priority(p % 10);
            switch (p % 5) {
                case 0 -> promo.minQuantity(2).triggerCategories(cat).freeItem().maxRedemptionQuantity(1).repeatable();
                case 1 -> promo.minSpend("20").triggerCategories(cat).percent("10")
                        .targetCategories("CAT-" + (p + 1) % 5);
                case 2 -> promo.minQuantity(3).triggerCategories(cat).bonusPoints(100).repeatable();
                case 3 -> promo.percent("5").targetItems("ITEM-" + p % LINES);
                default -> promo.minQuantity(40).triggerCategories(cat).bonusPoints(500); // only ever "missed"
            }
            rules.add(new PromotionBulkItem(promo.build(), null, from, null, null, null));
        }
        rules.add(new PromotionBulkItem(Promo.id("BASE").pointsPerEuro("1").build(), null, from, null, null, null));
        promotions.bulkLoad(rules, true);
    }

    /** Personal coupon number {@code n}: two per customer, one on the basket and one on a category. */
    private PromotionBulkItem coupon(String id, int n) {
        Promo promo = Promo.id(id).customer("CUST-" + n / 2).coupon("CODE-" + id).priority(20);
        if (n % 2 == 0) {
            promo.minSpend("25").fixed("5.00");
        } else {
            promo.percent("10").targetCategories("CAT-" + n % 5);
        }
        return new PromotionBulkItem(promo.build(), null, from, null, null, null);
    }

    private CalculationRequest request(CalculationMode mode, int customer, boolean presentCoupon) {
        List<LineItem> lines = new ArrayList<>(LINES);
        for (int i = 0; i < LINES; i++) {
            lines.add(new LineItem(i + 1, "ITEM-" + i, "CAT-" + i % 5, 1 + (i + customer) % 4, null));
        }
        Set<String> coupons = presentCoupon ? Set.of("CODE-PC-" + 2 * customer) : Set.of();
        return new CalculationRequest("TX-" + customer, now, null, "EUR", mode,
                new CustomerContext("CUST-" + customer, "LOYALTY_MEMBER", null, coupons), lines);
    }

    private static long usedHeapMb() {
        for (int i = 0; i < 3; i++) {
            System.gc();
        }
        Runtime rt = Runtime.getRuntime();
        return (rt.totalMemory() - rt.freeMemory()) >> 20;
    }

    private static double seconds(long startNanos) {
        return (System.nanoTime() - startNanos) / 1e9;
    }

    private static long percentile(long[] sorted, double p) {
        return sorted[Math.max(0, (int) Math.ceil(sorted.length * p) - 1)];
    }

    private static double ms(long[] sorted, double p) {
        return percentile(sorted, p) / 1e6;
    }
}
