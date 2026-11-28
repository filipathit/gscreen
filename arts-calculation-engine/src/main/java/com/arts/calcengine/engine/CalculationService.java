package com.arts.calcengine.engine;

import com.arts.calcengine.api.dto.CalculationRequest;
import com.arts.calcengine.api.dto.RetailTransactionResponse;
import com.arts.calcengine.engine.CalculationExceptions.InvalidRequestException;
import com.arts.calcengine.index.SnapshotHolder;
import org.springframework.stereotype.Service;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Application boundary of the engine: validates the request against the 7-day window (the only place
 * a clock is consulted), pins one snapshot and delegates to the pure {@link CalculationEngine}.
 */
@Service
public class CalculationService {
    public static final Duration MAX_HISTORY = Duration.ofDays(7);
    static final int MAX_LINES = 1_000;
    static final int MAX_QUANTITY = 100_000;

    private final SnapshotHolder snapshots;
    private final Clock clock;
    private final CalculationEngine engine = new CalculationEngine();

    public CalculationService(SnapshotHolder snapshots, Clock clock) {
        this.snapshots = snapshots;
        this.clock = clock;
    }

    public RetailTransactionResponse calculate(CalculationRequest request) {
        long start = System.nanoTime();
        validate(request, clock.instant().minus(MAX_HISTORY));
        RetailTransactionResponse response = engine.calculate(request, snapshots.current());
        return response.withProcessingTimeMs((System.nanoTime() - start) / 1_000L / 1_000d);
    }

    private static void validate(CalculationRequest request, Instant oldestAllowed) {
        if (request == null) {
            throw new InvalidRequestException("Request body is required");
        }
        if (request.transactionTimestamp() == null) {
            throw new InvalidRequestException("transactionTimestamp is required");
        }
        checkWindow("transactionTimestamp", request.transactionTimestamp(), oldestAllowed);
        if (request.calculationReferenceTime() != null) {
            checkWindow("calculationReferenceTime", request.calculationReferenceTime(), oldestAllowed);
        }
        List<CalculationRequest.LineItem> items = request.lineItems();
        if (items == null || items.isEmpty()) {
            throw new InvalidRequestException("lineItems must contain at least one line");
        }
        if (items.size() > MAX_LINES) {
            throw new InvalidRequestException("lineItems must not exceed " + MAX_LINES + " lines");
        }
        Set<Integer> numbers = new HashSet<>(items.size() * 2);
        for (int i = 0; i < items.size(); i++) {
            CalculationRequest.LineItem li = items.get(i);
            if (li == null || li.itemId() == null || li.itemId().isBlank()) {
                throw new InvalidRequestException("lineItems[" + i + "].itemId is required");
            }
            if (li.quantity() == null || li.quantity() <= 0 || li.quantity() > MAX_QUANTITY) {
                throw new InvalidRequestException("lineItems[" + i + "].quantity must be between 1 and " + MAX_QUANTITY);
            }
            if (!numbers.add(li.lineItemNumber() != null ? li.lineItemNumber() : i + 1)) {
                throw new InvalidRequestException("lineItems[" + i + "].lineItemNumber is not unique");
            }
            if (li.pricingTimestamp() != null) {
                checkWindow("lineItems[" + i + "].pricingTimestamp", li.pricingTimestamp(), oldestAllowed);
            }
        }
    }

    private static void checkWindow(String field, Instant value, Instant oldestAllowed) {
        if (value.isBefore(oldestAllowed)) {
            throw new InvalidRequestException(field + " " + value + " is more than 7 days in the past");
        }
    }
}
