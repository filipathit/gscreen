package com.arts.calcengine.api.dto;

import com.arts.calcengine.domain.Enums.CalculationMode;

import java.time.Instant;
import java.util.List;
import java.util.Set;

public record CalculationRequest(String transactionId, Instant transactionTimestamp,
                                 Instant calculationReferenceTime, String currency,
                                 CalculationMode calculationMode, CustomerContext customerContext,
                                 List<LineItem> lineItems) {

    public CalculationRequest {
        calculationMode = calculationMode == null ? CalculationMode.CART_PREVIEW : calculationMode;
        currency = currency == null ? "EUR" : currency;
        customerContext = customerContext == null ? CustomerContext.ANONYMOUS : customerContext;
    }

    public record CustomerContext(String customerId, String segment, String loyaltyTier, Set<String> couponCodes) {
        public static final CustomerContext ANONYMOUS = new CustomerContext(null, null, null, null);

        public CustomerContext {
            couponCodes = couponCodes == null ? Set.of() : couponCodes;
        }
    }

    /** ARTS SaleReturnLineItem. {@code pricingTimestamp} falls back to the transaction timestamp. */
    public record LineItem(Integer lineItemNumber, String itemId, String categoryId, Integer quantity,
                           Instant pricingTimestamp) {
    }
}
