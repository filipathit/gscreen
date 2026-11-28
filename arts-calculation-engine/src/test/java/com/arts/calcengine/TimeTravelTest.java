package com.arts.calcengine;

import com.arts.calcengine.api.dto.CalculationRequest;
import com.arts.calcengine.api.dto.CalculationRequest.LineItem;
import com.arts.calcengine.api.dto.IngestionDtos.IngestionResult;
import com.arts.calcengine.api.dto.IngestionDtos.PriceDelta;
import com.arts.calcengine.api.dto.IngestionDtos.PromotionDelta;
import com.arts.calcengine.api.dto.RetailTransactionResponse;
import com.arts.calcengine.domain.Enums.CalculationMode;
import com.arts.calcengine.engine.CalculationExceptions.InvalidRequestException;
import com.arts.calcengine.engine.CalculationExceptions.PriceNotFoundException;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.Instant;
import java.util.List;

import static com.arts.calcengine.EngineFixture.Promo;
import static com.arts.calcengine.EngineFixture.bd;
import static com.arts.calcengine.EngineFixture.lineOf;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** 1. Time travel and multiple pricing timestamps in one basket. */
class TimeTravelTest {
    private static final Instant TWO_PM = Instant.parse("2026-03-10T14:00:00Z");
    private static final Instant ANNOUNCED = Instant.parse("2026-03-10T13:00:00Z");

    private final EngineFixture fx = new EngineFixture().price("A", "10.00", "21");

    private RetailTransactionResponse basket(Instant referenceTime) {
        return fx.service.calculate(new CalculationRequest("TX-TT", Instant.parse("2026-03-10T14:05:00Z"),
                referenceTime, "EUR", CalculationMode.CHECKOUT_SETTLEMENT, null, List.of(
                new LineItem(1, "A", "CAT", 1, Instant.parse("2026-03-10T13:59:00Z")),
                new LineItem(2, "A", "CAT", 1, Instant.parse("2026-03-10T14:01:00Z")))));
    }

    private PriceDelta deltaAtTwo() {
        return new PriceDelta("A", bd("12.00"), null, null, TWO_PM, null, ANNOUNCED, null);
    }

    @Test
    void deltaAt1400AffectsOnlyTheLinePricedAfterIt() {
        fx.prices.applyDeltas(List.of(deltaAtTwo()));

        RetailTransactionResponse response = basket(null);

        assertThat(lineOf(response, 1).baseUnitPrice()).isEqualByComparingTo("10.00");
        assertThat(lineOf(response, 2).baseUnitPrice()).isEqualByComparingTo("12.00");
        assertThat(response.totals().grandTotal()).isEqualByComparingTo("22.00");
    }

    @Test
    void deltaIsIdempotentAndClosesThePreviousWindow() {
        IngestionResult first = fx.prices.applyDeltas(List.of(deltaAtTwo()));
        IngestionResult replay = fx.prices.applyDeltas(List.of(deltaAtTwo()));

        assertThat(first.applied()).isEqualTo(1);
        assertThat(replay.applied()).isZero();
        assertThat(replay.skipped()).isEqualTo(1);
        // original window + closed copy (validTo = 14:00) + new window (validFrom = 14:00)
        assertThat(fx.storedPrices).hasSize(3);
        assertThat(fx.storedPrices).anySatisfy(r -> {
            assertThat(r.unitPrice()).isEqualByComparingTo("10.00");
            assertThat(r.validTo()).isEqualTo(TWO_PM);
        });
        assertThat(fx.storedPrices).anySatisfy(r -> {
            assertThat(r.unitPrice()).isEqualByComparingTo("12.00");
            assertThat(r.validFrom()).isEqualTo(TWO_PM);
        });
    }

    @Test
    void referenceTimeBeforeTheDeltaWasKnownReproducesTheOldResult() {
        RetailTransactionResponse before = basket(null);
        fx.prices.applyDeltas(List.of(deltaAtTwo()));

        RetailTransactionResponse asKnownBefore = basket(ANNOUNCED.minusSeconds(60));

        assertThat(asKnownBefore.totals()).isEqualTo(before.totals());
        assertThat(lineOf(asKnownBefore, 2).baseUnitPrice()).isEqualByComparingTo("10.00");
    }

    @Test
    void promotionDeltaAlsoRespectsTheLinePricingTimestamp() {
        fx.promotions.applyDeltas(List.of(new PromotionDelta(
                Promo.id("TEN").percent("10").targetItems("A").build(), TWO_PM, null, ANNOUNCED, null)));

        RetailTransactionResponse response = basket(null);

        assertThat(lineOf(response, 1).appliedModifiers()).isEmpty();
        assertThat(lineOf(response, 2).totalAmount()).isEqualByComparingTo("9.00");
    }

    @Test
    void sameInputGivesIdenticalOutput() {
        fx.prices.applyDeltas(List.of(deltaAtTwo()));
        assertThat(basket(null).withProcessingTimeMs(0)).isEqualTo(basket(null).withProcessingTimeMs(0));
    }

    @Test
    void timestampsOlderThanSevenDaysAreRejected() {
        Instant tooOld = EngineFixture.NOW.minus(Duration.ofDays(7)).minusSeconds(1);
        assertThatThrownBy(() -> fx.service.calculate(new CalculationRequest("TX", tooOld, null, "EUR", null, null,
                List.of(new LineItem(1, "A", null, 1, null)))))
                .isInstanceOf(InvalidRequestException.class).hasMessageContaining("7 days");
        assertThatThrownBy(() -> fx.service.calculate(new CalculationRequest("TX", EngineFixture.NOW, null, "EUR",
                null, null, List.of(new LineItem(1, "A", null, 1, tooOld)))))
                .isInstanceOf(InvalidRequestException.class).hasMessageContaining("pricingTimestamp");
    }

    @Test
    void unknownItemHasNoPrice() {
        assertThatThrownBy(() -> fx.preview(EngineFixture.line(1, "NOPE", null, 1)))
                .isInstanceOf(PriceNotFoundException.class);
    }
}
