package com.arts.calcengine;

import com.arts.calcengine.api.dto.RetailTransactionResponse;
import com.arts.calcengine.api.dto.RetailTransactionResponse.LineItemResult;
import com.arts.calcengine.api.dto.RetailTransactionResponse.TaxSummary;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.math.BigDecimal;

import static com.arts.calcengine.EngineFixture.Promo;
import static com.arts.calcengine.EngineFixture.line;
import static com.arts.calcengine.EngineFixture.lineOf;
import static org.assertj.core.api.Assertions.assertThat;

/** 7. Pro-rata distribution of basket discounts and VAT split over 6%, 12% and 21% without cent differences. */
class ProRataTaxTest {

    private EngineFixture fixture(String basketDiscount) {
        return new EngineFixture().price("BOOK", "9.99", "6").price("MEAL", "14.95", "12").price("WINE", "33.33", "21")
                .promotion(Promo.id("BASKET").minSpend("20").fixed(basketDiscount));
    }

    @ParameterizedTest
    @ValueSource(strings = {"10.00", "0.01", "3.33", "7.77", "25.00"})
    void basketDiscountIsDistributedWithoutCentDifferences(String discount) {
        RetailTransactionResponse r = fixture(discount)
                .preview(line(1, "BOOK", "B", 1), line(2, "MEAL", "M", 3), line(3, "WINE", "W", 1));

        BigDecimal subTotal = new BigDecimal("88.17"); // 9.99 + 44.85 + 33.33
        assertThat(r.totals().subTotal()).isEqualByComparingTo(subTotal);
        assertThat(r.totals().totalDiscount()).isEqualByComparingTo(discount);
        assertThat(r.totals().grandTotal()).isEqualByComparingTo(subTotal.subtract(new BigDecimal(discount)));
        assertThat(r.transactionModifiers()).singleElement()
                .satisfies(m -> assertThat(m.amount()).isEqualByComparingTo(discount));

        BigDecimal lineTotals = BigDecimal.ZERO;
        BigDecimal lineTaxes = BigDecimal.ZERO;
        for (LineItemResult l : r.lineItems()) {
            assertThat(l.totalAmount().scale()).isEqualTo(2);
            assertThat(l.taxAmount().scale()).isEqualTo(2);
            assertThat(l.totalAmount()).isLessThanOrEqualTo(l.extendedAmount());
            lineTotals = lineTotals.add(l.totalAmount());
            lineTaxes = lineTaxes.add(l.taxAmount());
        }
        assertThat(lineTotals).isEqualByComparingTo(r.totals().grandTotal());
        assertThat(lineTaxes).isEqualByComparingTo(r.totals().totalTax());

        assertThat(r.taxSummaries()).extracting(t -> t.taxRate().intValueExact()).containsExactly(6, 12, 21);
        BigDecimal summaryTax = BigDecimal.ZERO;
        BigDecimal summaryGross = BigDecimal.ZERO;
        for (TaxSummary t : r.taxSummaries()) {
            summaryTax = summaryTax.add(t.taxAmount());
            summaryGross = summaryGross.add(t.taxableAmount()).add(t.taxAmount());
        }
        assertThat(summaryTax).isEqualByComparingTo(r.totals().totalTax());
        assertThat(summaryGross).isEqualByComparingTo(r.totals().grandTotal());
    }

    @Test
    void sharesAreProportionalAndTheRoundingCentGoesToTheLargestLine() {
        RetailTransactionResponse r = fixture("10.00")
                .preview(line(1, "BOOK", "B", 1), line(2, "MEAL", "M", 3), line(3, "WINE", "W", 1));

        // 10.00 * 9.99/88.17 = 1.133 -> 1.13 ; 10.00 * 44.85/88.17 = 5.087 -> 5.09 ; 10.00 * 33.33/88.17 = 3.780 -> 3.78
        assertThat(lineOf(r, 1).totalAmount()).isEqualByComparingTo("8.86");
        assertThat(lineOf(r, 2).totalAmount()).isEqualByComparingTo("39.76");
        assertThat(lineOf(r, 3).totalAmount()).isEqualByComparingTo("29.55");
        // VAT is included in the price: 8.86 * 6/106 = 0.50 ; 39.76 * 12/112 = 4.26 ; 29.55 * 21/121 = 5.13
        assertThat(lineOf(r, 1).taxAmount()).isEqualByComparingTo("0.50");
        assertThat(lineOf(r, 2).taxAmount()).isEqualByComparingTo("4.26");
        assertThat(lineOf(r, 3).taxAmount()).isEqualByComparingTo("5.13");
    }

    @Test
    void remainderCentIsCorrectedOnTheLargestLine() {
        // three equal lines: 0.10 / 3 = 0.03 each, the missing cent goes to the first (largest) line
        RetailTransactionResponse r = new EngineFixture().price("X", "10.00", "21")
                .promotion(Promo.id("BASKET").fixed("0.10"))
                .preview(line(1, "X", "C", 1), line(2, "X", "C", 1), line(3, "X", "C", 1));

        assertThat(lineOf(r, 1).totalAmount()).isEqualByComparingTo("9.96");
        assertThat(lineOf(r, 2).totalAmount()).isEqualByComparingTo("9.97");
        assertThat(lineOf(r, 3).totalAmount()).isEqualByComparingTo("9.97");
        assertThat(r.totals().grandTotal()).isEqualByComparingTo("29.90");
    }
}
