package com.arts.calcengine;

import com.arts.calcengine.api.dto.CalculationRequest;
import com.arts.calcengine.api.dto.CalculationRequest.CustomerContext;
import com.arts.calcengine.api.dto.CalculationRequest.LineItem;
import com.arts.calcengine.api.dto.IngestionDtos.PriceBulkItem;
import com.arts.calcengine.api.dto.IngestionDtos.PromotionBulkItem;
import com.arts.calcengine.api.dto.RetailTransactionResponse;
import com.arts.calcengine.api.dto.RetailTransactionResponse.LineItemResult;
import com.arts.calcengine.domain.Enums.CalculationMode;
import com.arts.calcengine.domain.Enums.ConflictResolution;
import com.arts.calcengine.domain.Enums.RecurrencePolicy;
import com.arts.calcengine.domain.Enums.RewardKind;
import com.arts.calcengine.domain.Enums.StackabilityPolicy;
import com.arts.calcengine.domain.PriceRecord;
import com.arts.calcengine.domain.PromotionDefinition;
import com.arts.calcengine.domain.PromotionRecord;
import com.arts.calcengine.engine.CalculationService;
import com.arts.calcengine.index.SnapshotHolder;
import com.arts.calcengine.ingestion.DefaultPriceIngestionService;
import com.arts.calcengine.ingestion.DefaultPromotionIngestionService;
import com.arts.calcengine.persistence.RecordStores.PriceRecordStore;
import com.arts.calcengine.persistence.RecordStores.PromotionRecordStore;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/** Engine wired without Spring or a database: fixed clock, in-memory record stores. */
final class EngineFixture {
    static final Instant NOW = Instant.parse("2026-03-10T18:00:00Z");
    /** Start of the loaded history, inside the 7-day window. */
    static final Instant T0 = NOW.minus(Duration.ofDays(6));

    final SnapshotHolder snapshots = new SnapshotHolder();
    final List<PriceRecord> storedPrices = new ArrayList<>();
    final List<PromotionRecord> storedPromotions = new ArrayList<>();
    final DefaultPriceIngestionService prices;
    final DefaultPromotionIngestionService promotions;
    final CalculationService service;

    EngineFixture() {
        Clock clock = Clock.fixed(NOW, ZoneOffset.UTC);
        prices = new DefaultPriceIngestionService(snapshots, new PriceRecordStore() {
            public void insertAll(List<PriceRecord> records) {
                storedPrices.addAll(records);
            }

            public List<PriceRecord> loadAll() {
                return storedPrices;
            }

            public int deleteExpired(Instant cutoff) {
                return 0;
            }

            public void deleteAll() {
                storedPrices.clear();
            }
        }, clock);
        promotions = new DefaultPromotionIngestionService(snapshots, new PromotionRecordStore() {
            public void insertAll(List<PromotionRecord> records) {
                storedPromotions.addAll(records);
            }

            public List<PromotionRecord> loadAll() {
                return storedPromotions;
            }

            public int deleteExpired(Instant cutoff) {
                return 0;
            }

            public void deleteAll() {
                storedPromotions.clear();
            }
        }, clock);
        service = new CalculationService(snapshots, clock);
    }

    EngineFixture price(String itemId, String unitPrice, String taxRate) {
        prices.bulkLoad(List.of(new PriceBulkItem(itemId, null, new BigDecimal(unitPrice), new BigDecimal(taxRate),
                false, T0, null, null, null)), false);
        return this;
    }

    EngineFixture markedDownPrice(String itemId, String unitPrice, String taxRate) {
        prices.bulkLoad(List.of(new PriceBulkItem(itemId, null, new BigDecimal(unitPrice), new BigDecimal(taxRate),
                true, T0, null, null, null)), false);
        return this;
    }

    EngineFixture promotion(Promo promo) {
        promotions.bulkLoad(List.of(new PromotionBulkItem(promo.build(), null, T0, null, null, null)), false);
        return this;
    }

    RetailTransactionResponse calculate(CalculationMode mode, CustomerContext customer, LineItem... lines) {
        return service.calculate(new CalculationRequest("TX-1", NOW.minus(Duration.ofHours(1)), null, "EUR", mode,
                customer, List.of(lines)));
    }

    RetailTransactionResponse preview(LineItem... lines) {
        return calculate(CalculationMode.CART_PREVIEW, null, lines);
    }

    static LineItem line(int number, String itemId, String categoryId, int quantity) {
        return new LineItem(number, itemId, categoryId, quantity, null);
    }

    static LineItemResult lineOf(RetailTransactionResponse response, int number) {
        return response.lineItems().stream().filter(l -> l.lineItemNumber() == number).findFirst().orElseThrow();
    }

    static BigDecimal bd(String v) {
        return new BigDecimal(v);
    }

    /** Small fluent builder for promotion definitions. */
    static final class Promo {
        private final String id;
        private int priority;
        private BigDecimal minSpend;
        private Integer minQuantity;
        private Set<String> triggerItems;
        private Set<String> triggerCategories;
        private String segment;
        private String coupon;
        private String customer;
        private RewardKind kind;
        private BigDecimal value;
        private Integer points;
        private Set<String> targetItems;
        private Set<String> targetCategories;
        private Integer maxRedemptionQuantity;
        private Boolean excludeMarkedDown;
        private RecurrencePolicy recurrence;
        private Integer maxApplications;
        private StackabilityPolicy stackability;
        private ConflictResolution conflictResolution;

        private Promo(String id) {
            this.id = id;
        }

        static Promo id(String id) {
            return new Promo(id);
        }

        Promo priority(int p) {
            priority = p;
            return this;
        }

        Promo minSpend(String amount) {
            minSpend = new BigDecimal(amount);
            return this;
        }

        Promo minQuantity(int q) {
            minQuantity = q;
            return this;
        }

        Promo triggerItems(String... ids) {
            triggerItems = Set.of(ids);
            return this;
        }

        Promo triggerCategories(String... ids) {
            triggerCategories = Set.of(ids);
            return this;
        }

        Promo segment(String s) {
            segment = s;
            return this;
        }

        Promo coupon(String c) {
            coupon = c;
            return this;
        }

        Promo customer(String customerId) {
            customer = customerId;
            return this;
        }

        Promo percent(String pct) {
            kind = RewardKind.PERCENTAGE_DISCOUNT;
            value = new BigDecimal(pct);
            return this;
        }

        Promo fixed(String amount) {
            kind = RewardKind.FIXED_AMOUNT_DISCOUNT;
            value = new BigDecimal(amount);
            return this;
        }

        Promo freeItem() {
            kind = RewardKind.FREE_ITEM;
            return this;
        }

        Promo pointsPerEuro(String rate) {
            kind = RewardKind.POINTS_PER_AMOUNT;
            value = new BigDecimal(rate);
            return this;
        }

        Promo bonusPoints(int p) {
            kind = RewardKind.POINTS_FIXED;
            points = p;
            return this;
        }

        Promo pointsMultiplier(String m) {
            kind = RewardKind.POINTS_MULTIPLIER;
            value = new BigDecimal(m);
            return this;
        }

        Promo targetItems(String... ids) {
            targetItems = Set.of(ids);
            return this;
        }

        Promo targetCategories(String... ids) {
            targetCategories = Set.of(ids);
            return this;
        }

        Promo maxRedemptionQuantity(int q) {
            maxRedemptionQuantity = q;
            return this;
        }

        Promo excludeMarkedDown() {
            excludeMarkedDown = true;
            return this;
        }

        Promo repeatable() {
            recurrence = RecurrencePolicy.REPEATABLE;
            return this;
        }

        Promo once() {
            recurrence = RecurrencePolicy.ONCE_PER_TRANSACTION;
            return this;
        }

        Promo maxApplications(int m) {
            maxApplications = m;
            return this;
        }

        Promo stackability(StackabilityPolicy s) {
            stackability = s;
            return this;
        }

        Promo bestDeal() {
            conflictResolution = ConflictResolution.BEST_DEAL_FOR_CUSTOMER;
            return this;
        }

        PromotionDefinition build() {
            return new PromotionDefinition(id, "Promotion " + id, "Description " + id, priority,
                    new PromotionDefinition.Qualification(minSpend, minQuantity, triggerItems, triggerCategories,
                            segment, coupon, customer),
                    new PromotionDefinition.Reward(kind, value, points, targetItems, targetCategories,
                            maxRedemptionQuantity, excludeMarkedDown, null),
                    recurrence, maxApplications, stackability, conflictResolution);
        }
    }
}
