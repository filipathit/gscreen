package com.arts.calcengine;

import com.arts.calcengine.api.dto.CalculationRequest;
import com.arts.calcengine.api.dto.CalculationRequest.CustomerContext;
import com.arts.calcengine.api.dto.CalculationRequest.LineItem;
import com.arts.calcengine.api.dto.RetailTransactionResponse;
import com.arts.calcengine.config.StartupInitializer;
import com.arts.calcengine.domain.Enums.CalculationMode;
import com.arts.calcengine.engine.CalculationService;
import com.arts.calcengine.index.EngineSnapshot;
import com.arts.calcengine.index.SnapshotHolder;
import com.arts.calcengine.ingestion.PriceIngestionService;
import com.arts.calcengine.ingestion.PromotionIngestionService;
import com.arts.calcengine.ingestion.RetentionService;
import com.arts.calcengine.persistence.RecordStores.PriceRecordStore;
import com.arts.calcengine.seed.DataSeeder;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;

import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Set;

import static com.arts.calcengine.EngineFixture.lineOf;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** REST endpoints, JDBC persistence, index reload and the demo data, on the full Spring context. */
@SpringBootTest
@AutoConfigureMockMvc
class ApiIntegrationTest {
    @Autowired
    MockMvc mvc;
    @Autowired
    PriceIngestionService prices;
    @Autowired
    PromotionIngestionService promotions;
    @Autowired
    PriceRecordStore priceStore;
    @Autowired
    SnapshotHolder snapshots;
    @Autowired
    StartupInitializer initializer;
    @Autowired
    CalculationService service;
    @Autowired
    DataSeeder seeder;
    @Autowired
    RetentionService retention;

    @BeforeEach
    void reset() {
        prices.bulkLoad(List.of(), true);
        promotions.bulkLoad(List.of(), true);
    }

    private String calculateBody(Instant timestamp, String mode) {
        return """
                {"transactionId":"TX-API","transactionTimestamp":"%s","currency":"EUR","calculationMode":"%s",
                 "customerContext":{"customerId":"C1","segment":"LOYALTY_MEMBER","couponCodes":[]},
                 "lineItems":[{"lineItemNumber":1,"itemId":"TEA","categoryId":"DRINKS","quantity":2}]}
                """.formatted(timestamp, mode);
    }

    @Test
    void ingestThenCalculateOverRest() throws Exception {
        Instant now = Instant.now();
        Instant from = now.minus(Duration.ofDays(5));
        mvc.perform(post("/api/v1/ingestion/prices/bulk").contentType(MediaType.APPLICATION_JSON).content("""
                        [{"itemId":"TEA","unitPrice":4.00,"taxRate":6,"validFrom":"%s"}]""".formatted(from)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.applied").value(1));
        mvc.perform(post("/api/v1/ingestion/promotions/bulk").contentType(MediaType.APPLICATION_JSON).content("""
                        [{"validFrom":"%s","definition":{"promotionId":"TEA-3","name":"Thee 3 voor 2",
                          "qualification":{"minQuantity":3,"triggerItemIds":["TEA"]},
                          "reward":{"kind":"FREE_ITEM","maxRedemptionQuantity":1},
                          "recurrencePolicy":"REPEATABLE","stackabilityPolicy":"EXCLUSIVE"}}]""".formatted(from)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.applied").value(1));
        // delta endpoint accepts a single object: price goes up one hour ago
        mvc.perform(post("/api/v1/ingestion/prices/delta").contentType(MediaType.APPLICATION_JSON).content("""
                        {"itemId":"TEA","unitPrice":4.50,"effectiveTimestamp":"%s","createdAt":"%s"}"""
                        .formatted(now.minus(Duration.ofHours(1)), now.minus(Duration.ofHours(2)))))
                .andExpect(status().isOk()).andExpect(jsonPath("$.applied").value(1));

        mvc.perform(post("/api/v1/transactions/calculate").contentType(MediaType.APPLICATION_JSON)
                        .content(calculateBody(now, "CART_PREVIEW")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.calculationMode").value("CART_PREVIEW"))
                .andExpect(jsonPath("$.lineItems[0].baseUnitPrice").value(4.50))
                .andExpect(jsonPath("$.totals.grandTotal").value(9.00))
                .andExpect(jsonPath("$.taxSummaries[0].taxAmount").value(0.51))
                .andExpect(jsonPath("$.missedPromotions[0].promotionId").value("TEA-3"))
                .andExpect(jsonPath("$.missedPromotions[0].missReason").value("MISSING_QUALIFICATION_QUANTITY"))
                .andExpect(jsonPath("$.processingTimeMs").isNumber());
        mvc.perform(post("/api/v1/transactions/calculate").contentType(MediaType.APPLICATION_JSON)
                        .content(calculateBody(now.minus(Duration.ofHours(3)), "CHECKOUT_SETTLEMENT")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totals.grandTotal").value(8.00))
                .andExpect(jsonPath("$.missedPromotions").isEmpty());
    }

    @Test
    void invalidRequestsAreRejected() throws Exception {
        mvc.perform(post("/api/v1/transactions/calculate").contentType(MediaType.APPLICATION_JSON)
                        .content(calculateBody(Instant.now().minus(Duration.ofDays(8)), "CART_PREVIEW")))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.detail").value(org.hamcrest.Matchers.containsString("7 days")));
        mvc.perform(post("/api/v1/transactions/calculate").contentType(MediaType.APPLICATION_JSON)
                        .content(calculateBody(Instant.now(), "CART_PREVIEW")))
                .andExpect(status().isUnprocessableEntity());
        mvc.perform(post("/api/v1/transactions/calculate").contentType(MediaType.APPLICATION_JSON).content("{oops"))
                .andExpect(status().isBadRequest());
        mvc.perform(post("/api/v1/ingestion/promotions/bulk").contentType(MediaType.APPLICATION_JSON).content("""
                        [{"validFrom":"2026-01-01T00:00:00Z","definition":{"promotionId":"BAD"}}]"""))
                .andExpect(status().isBadRequest());
    }

    @Test
    void seededHistoryIsPersistedAndSurvivesAnIndexReload() {
        seeder.seed();
        Instant now = Instant.now();
        Instant today = now.truncatedTo(ChronoUnit.DAYS);
        CustomerContext member = new CustomerContext("C1", "LOYALTY_MEMBER", "GOLD", Set.of());

        // priced today: BROEK-SOK is "free socks"; priced two days ago: it was still 50%
        RetailTransactionResponse current = service.calculate(request(now, null, member));
        RetailTransactionResponse historic = service.calculate(request(now, today.minus(Duration.ofDays(2)), member));

        assertThat(lineOf(current, 2).appliedModifiers().get(0).amount()).isEqualByComparingTo("12.99");
        assertThat(lineOf(historic, 2).appliedModifiers().get(0).amount()).isEqualByComparingTo("6.50");
        assertThat(lineOf(historic, 2).appliedModifiers().get(0).promotionVersion())
                .isLessThan(lineOf(current, 2).appliedModifiers().get(0).promotionVersion());
        assertThat(current.loyaltySummary().basePointsEarned()).isPositive();
        assertThat(current.transactionModifiers()).anySatisfy(m -> assertThat(m.promotionId()).isEqualTo("LEDEN-5"));

        // wipe the in-memory index and rebuild it from the database: same answer
        assertThat(priceStore.loadAll()).hasSizeGreaterThan(11);
        snapshots.update(s -> EngineSnapshot.EMPTY);
        initializer.run(null);
        assertThat(service.calculate(request(now, null, member)).withProcessingTimeMs(0))
                .isEqualTo(current.withProcessingTimeMs(0));

        // nothing in the demo data is older than the retention window
        assertThat(retention.purgeExpired()).isZero();
    }

    private static CalculationRequest request(Instant timestamp, Instant pricingTimestamp, CustomerContext customer) {
        return new CalculationRequest("TX-SEED", timestamp, null, "EUR", CalculationMode.CHECKOUT_SETTLEMENT,
                customer, List.of(
                new LineItem(1, "JEANS-SLIM", "BROEKEN", 2, pricingTimestamp),
                new LineItem(2, "SOKKEN-3PACK", "SOKKEN", 1, pricingTimestamp),
                new LineItem(3, "BIO-MUESLI", "BIO", 2, pricingTimestamp)));
    }
}
