package com.arts.calcengine.domain;

import java.math.BigDecimal;
import java.time.Instant;

/** Bitemporal price of an item. {@code unitPrice} includes VAT; {@code taxRate} is a percentage (e.g. 21.00). */
public record PriceRecord(String itemId, long version, BigDecimal unitPrice, BigDecimal taxRate, boolean markedDown,
                          Instant validFrom, Instant validTo, Instant createdAt, boolean deleted)
        implements BitemporalRecord {

    public PriceRecord {
        unitPrice = Money.normalize(unitPrice);
        taxRate = Money.normalize(taxRate);
        validFrom = Times.millis(validFrom);
        validTo = validTo == null ? Times.OPEN_END : Times.millis(validTo);
        createdAt = Times.millis(createdAt);
    }

    @Override
    public String key() {
        return itemId;
    }

    public boolean sameContent(PriceRecord o) {
        return deleted == o.deleted && markedDown == o.markedDown
                && unitPrice.compareTo(o.unitPrice) == 0 && taxRate.compareTo(o.taxRate) == 0;
    }

    public PriceRecord closedAt(Instant end, long newVersion, Instant created) {
        return new PriceRecord(itemId, newVersion, unitPrice, taxRate, markedDown, validFrom, end, created, deleted);
    }
}
