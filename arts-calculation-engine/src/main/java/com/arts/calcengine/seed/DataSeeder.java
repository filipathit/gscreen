package com.arts.calcengine.seed;

import com.arts.calcengine.api.dto.IngestionDtos.PriceBulkItem;
import com.arts.calcengine.api.dto.IngestionDtos.PriceDelta;
import com.arts.calcengine.api.dto.IngestionDtos.PromotionBulkItem;
import com.arts.calcengine.api.dto.IngestionDtos.PromotionDelta;
import com.arts.calcengine.domain.Enums.ConflictResolution;
import com.arts.calcengine.domain.Enums.RecurrencePolicy;
import com.arts.calcengine.domain.Enums.RewardKind;
import com.arts.calcengine.domain.Enums.StackabilityPolicy;
import com.arts.calcengine.domain.PromotionDefinition;
import com.arts.calcengine.domain.PromotionDefinition.Qualification;
import com.arts.calcengine.domain.PromotionDefinition.Reward;
import com.arts.calcengine.ingestion.PriceIngestionService;
import com.arts.calcengine.ingestion.PromotionIngestionService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Set;

/**
 * Demo data with a realistic history of the last 10 days: a price increase and a markdown that took
 * effect a few days ago, an expired promotion and one that was changed intraday.
 * Categories used in requests: BROEKEN, SOKKEN, KOFFIE, BIO, WIJN, BOEKEN, TRAITEUR.
 */
@Component
public class DataSeeder {
    private static final Logger log = LoggerFactory.getLogger(DataSeeder.class);

    private final PriceIngestionService prices;
    private final PromotionIngestionService promotions;
    private final Clock clock;

    public DataSeeder(PriceIngestionService prices, PromotionIngestionService promotions, Clock clock) {
        this.prices = prices;
        this.promotions = promotions;
        this.clock = clock;
    }

    public void seed() {
        Instant today = clock.instant().truncatedTo(ChronoUnit.DAYS);
        Instant start = today.minus(Duration.ofDays(10));

        prices.bulkLoad(List.of(
                price("JEANS-SLIM", "79.95", "21", start),
                price("CHINO-BEIGE", "59.95", "21", start),
                price("SOKKEN-3PACK", "12.99", "21", start),
                price("KOFFIE-BONEN-1KG", "14.49", "6", start),
                price("KOFFIE-CAPSULES", "4.29", "6", start),
                price("BIO-MUESLI", "5.49", "6", start),
                price("BIO-HAVERMELK", "2.39", "6", start),
                price("WIJN-ROOD-75CL", "9.99", "21", start),
                price("KOOKBOEK", "24.95", "6", start),
                price("LASAGNE-TRAITEUR", "8.50", "12", start),
                price("WINTERJAS", "149.00", "21", start)), false);

        // history: coffee got more expensive 3 days ago at 14:00, the winter coat was marked down 2 days ago
        Instant coffeeChange = today.minus(Duration.ofDays(3)).plus(Duration.ofHours(14));
        Instant markdown = today.minus(Duration.ofDays(2)).plus(Duration.ofHours(8));
        prices.applyDeltas(List.of(
                new PriceDelta("KOFFIE-BONEN-1KG", new BigDecimal("15.99"), null, null, coffeeChange, null,
                        coffeeChange.minus(Duration.ofHours(6)), null),
                new PriceDelta("WINTERJAS", new BigDecimal("99.00"), null, true, markdown, null,
                        markdown.minus(Duration.ofHours(12)), null)));

        promotions.bulkLoad(List.of(
                promo(new PromotionDefinition("BASE-POINTS", "Spaarpunten", "1 punt per euro na kortingen", 0,
                        Qualification.NONE,
                        new Reward(RewardKind.POINTS_PER_AMOUNT, BigDecimal.ONE, null, null, null, null, null, null),
                        null, null, null, null), start, null),
                promo(new PromotionDefinition("BROEK-SOK", "Broeken + sokken",
                        "Koop 2 broeken, 50% korting op 1 pak sokken", 50,
                        new Qualification(null, 2, null, Set.of("BROEKEN"), null, null, null),
                        new Reward(RewardKind.PERCENTAGE_DISCOUNT, new BigDecimal("50"), null, null,
                                Set.of("SOKKEN"), 1, true, null),
                        RecurrencePolicy.REPEATABLE, null, StackabilityPolicy.EXCLUSIVE,
                        ConflictResolution.PRIORITY), start, null),
                promo(new PromotionDefinition("KOFFIE-2PLUS1", "Koffie 2+1", "Koop 2 capsules, krijg 1 gratis", 40,
                        new Qualification(null, 2, Set.of("KOFFIE-CAPSULES"), null, null, null, null),
                        new Reward(RewardKind.FREE_ITEM, null, null, Set.of("KOFFIE-CAPSULES"), null, 1, null, null),
                        RecurrencePolicy.REPEATABLE, null, StackabilityPolicy.EXCLUSIVE,
                        ConflictResolution.BEST_DEAL_FOR_CUSTOMER), start, null),
                promo(new PromotionDefinition("KOFFIE-BONUS", "Koffie bonuspunten",
                        "Koop 3 koffieproducten, verdien 150 bonuspunten", 0,
                        new Qualification(null, 3, null, Set.of("KOFFIE"), null, null, null),
                        new Reward(RewardKind.POINTS_FIXED, null, 150, null, null, null, null, null),
                        RecurrencePolicy.REPEATABLE, 2, null, null), start, null),
                promo(new PromotionDefinition("BIO-DUBBEL", "Dubbele punten Bio", "Dubbele punten op categorie Bio", 0,
                        new Qualification(null, null, null, Set.of("BIO"), "LOYALTY_MEMBER", null, null),
                        new Reward(RewardKind.POINTS_MULTIPLIER, new BigDecimal("2"), null, null, Set.of("BIO"),
                                null, null, null),
                        null, null, null, null), start, null),
                promo(new PromotionDefinition("MAND-50-10", "€10 korting vanaf €50",
                        "Eenmalig €10 korting vanaf €50 met coupon WELKOM10", 10,
                        new Qualification(new BigDecimal("50"), null, null, null, null, "WELKOM10", null),
                        new Reward(RewardKind.FIXED_AMOUNT_DISCOUNT, new BigDecimal("10"), null, null, null, null,
                                null, null),
                        RecurrencePolicy.ONCE_PER_TRANSACTION, null, StackabilityPolicy.CUMULATIVE_CASCADE, null),
                        start, null),
                promo(new PromotionDefinition("LEDEN-5", "Ledenkorting", "5% ledenkorting op het hele mandje", 5,
                        new Qualification(null, null, null, null, "LOYALTY_MEMBER", null, null),
                        new Reward(RewardKind.PERCENTAGE_DISCOUNT, new BigDecimal("5"), null, null, null, null,
                                true, null),
                        null, null, StackabilityPolicy.CUMULATIVE_CASCADE, null), start, null),
                // personal coupon: only customer KLANT-1001 can redeem it, and only with the code
                promo(new PromotionDefinition("PC-1001-VERJAARDAG", "Verjaardagscoupon",
                        "Persoonlijke coupon: €5 korting vanaf €25", 20,
                        new Qualification(new BigDecimal("25"), null, null, null, null, "VERJAARDAG-1001",
                                "KLANT-1001"),
                        new Reward(RewardKind.FIXED_AMOUNT_DISCOUNT, new BigDecimal("5"), null, null, null, null,
                                null, null),
                        RecurrencePolicy.ONCE_PER_TRANSACTION, null, StackabilityPolicy.CUMULATIVE_CASCADE, null),
                        start, null),
                // ran last week only: still reachable through time travel
                promo(new PromotionDefinition("WIJNWEEK", "Wijnweek", "20% korting op wijn", 30,
                        Qualification.NONE,
                        new Reward(RewardKind.PERCENTAGE_DISCOUNT, new BigDecimal("20"), null, null, Set.of("WIJN"),
                                null, null, null),
                        null, null, StackabilityPolicy.CUMULATIVE_ORIGINAL_BASE, null),
                        start, today.minus(Duration.ofDays(4)))), false);

        // intraday change yesterday at noon: the trousers/socks deal went from 50% to 100% (free socks)
        Instant upgrade = today.minus(Duration.ofDays(1)).plus(Duration.ofHours(12));
        promotions.applyDeltas(List.of(new PromotionDelta(
                new PromotionDefinition("BROEK-SOK", "Broeken + sokken", "Koop 2 broeken, gratis pak sokken", 50,
                        new Qualification(null, 2, null, Set.of("BROEKEN"), null, null, null),
                        new Reward(RewardKind.FREE_ITEM, null, null, null, Set.of("SOKKEN"), 1, true, null),
                        RecurrencePolicy.REPEATABLE, null, StackabilityPolicy.EXCLUSIVE, ConflictResolution.PRIORITY),
                upgrade, null, upgrade.minus(Duration.ofHours(2)), null)));
        log.info("Demo data seeded (history starts at {})", start);
    }

    private static PriceBulkItem price(String itemId, String unitPrice, String taxRate, Instant validFrom) {
        return new PriceBulkItem(itemId, null, new BigDecimal(unitPrice), new BigDecimal(taxRate), false, validFrom,
                null, null, null);
    }

    private static PromotionBulkItem promo(PromotionDefinition definition, Instant validFrom, Instant validTo) {
        return new PromotionBulkItem(definition, null, validFrom, validTo, null, null);
    }
}
