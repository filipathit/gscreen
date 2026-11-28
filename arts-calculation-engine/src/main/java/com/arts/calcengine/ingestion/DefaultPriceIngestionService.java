package com.arts.calcengine.ingestion;

import com.arts.calcengine.api.dto.IngestionDtos.IngestionResult;
import com.arts.calcengine.api.dto.IngestionDtos.PriceBulkItem;
import com.arts.calcengine.api.dto.IngestionDtos.PriceDelta;
import com.arts.calcengine.domain.PriceRecord;
import com.arts.calcengine.domain.Times;
import com.arts.calcengine.engine.CalculationExceptions.InvalidRequestException;
import com.arts.calcengine.index.EngineSnapshot;
import com.arts.calcengine.index.PriceIndex;
import com.arts.calcengine.index.SnapshotHolder;
import com.arts.calcengine.index.Timeline;
import com.arts.calcengine.persistence.RecordStores.PriceRecordStore;
import org.springframework.stereotype.Service;

import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

@Service
public class DefaultPriceIngestionService implements PriceIngestionService {
    private final SnapshotHolder snapshots;
    private final PriceRecordStore store;
    private final Clock clock;

    public DefaultPriceIngestionService(SnapshotHolder snapshots, PriceRecordStore store, Clock clock) {
        this.snapshots = snapshots;
        this.store = store;
        this.clock = clock;
    }

    /**
     * Persists the batch (JDBC batches of 1000), builds the next index next to the live one and swaps
     * it in atomically. Running calculations keep the snapshot they started with.
     */
    @Override
    public IngestionResult bulkLoad(List<PriceBulkItem> items, boolean replaceAll) {
        Instant now = clock.instant();
        int[] applied = new int[1];
        EngineSnapshot next = snapshots.update(current -> {
            PriceIndex base = replaceAll ? PriceIndex.EMPTY : current.prices();
            Map<String, Pending> pending = new HashMap<>();
            List<PriceRecord> fresh = new ArrayList<>(items.size());
            for (PriceBulkItem item : items) {
                require(item != null && item.itemId() != null && !item.itemId().isBlank(), "itemId is required");
                require(item.validFrom() != null, "validFrom is required for item " + item.itemId());
                boolean deleted = Boolean.TRUE.equals(item.deleted());
                require(deleted || (item.unitPrice() != null && item.unitPrice().signum() >= 0
                                && item.taxRate() != null && item.taxRate().signum() >= 0),
                        "unitPrice and taxRate (>= 0) are required for item " + item.itemId());
                Pending p = pending.computeIfAbsent(item.itemId(), k -> new Pending(base.timeline(k)));
                // master data is considered known from its validity start unless stated otherwise
                Instant createdAt = item.createdAt() != null ? item.createdAt()
                        : item.validFrom().isBefore(now) ? item.validFrom() : now;
                long version = item.version() != null ? item.version() : p.nextVersion;
                PriceRecord record = new PriceRecord(item.itemId(), version,
                        deleted && item.unitPrice() == null ? java.math.BigDecimal.ZERO : item.unitPrice(),
                        deleted && item.taxRate() == null ? java.math.BigDecimal.ZERO : item.taxRate(),
                        Boolean.TRUE.equals(item.markedDown()), item.validFrom(), item.validTo(), createdAt, deleted);
                require(record.validTo().isAfter(record.validFrom()), "validTo must be after validFrom for item "
                        + item.itemId());
                if (p.isDuplicate(record)) {
                    continue; // idempotent replay
                }
                p.accept(record);
                fresh.add(record);
            }
            if (replaceAll) {
                store.deleteAll();
            }
            if (fresh.isEmpty() && !replaceAll) {
                return current;
            }
            store.insertAll(fresh);
            applied[0] = fresh.size();
            return current.withPrices(base.withRecords(fresh)); // shadow build, then atomic swap
        });
        return new IngestionResult(items.size(), applied[0], items.size() - applied[0], next.generation());
    }

    /**
     * Idempotent intraday change: closes the window that is valid at the effective timestamp
     * ({@code previous.validTo = effectiveTimestamp}, as a new version so history stays reproducible)
     * and opens the new window ({@code validFrom = effectiveTimestamp}).
     */
    @Override
    public IngestionResult applyDeltas(List<PriceDelta> deltas) {
        Instant now = clock.instant();
        int[] applied = new int[1];
        EngineSnapshot next = snapshots.update(current -> {
            Map<String, Pending> pending = new HashMap<>();
            List<PriceRecord> fresh = new ArrayList<>(deltas.size() * 2);
            for (PriceDelta delta : deltas) {
                require(delta != null && delta.itemId() != null && !delta.itemId().isBlank(), "itemId is required");
                require(delta.effectiveTimestamp() != null, "effectiveTimestamp is required for item " + delta.itemId());
                Pending p = pending.computeIfAbsent(delta.itemId(), k -> new Pending(current.prices().timeline(k)));
                Instant effective = Times.millis(delta.effectiveTimestamp());
                Instant createdAt = delta.createdAt() != null ? delta.createdAt() : now;
                boolean deleted = Boolean.TRUE.equals(delta.deleted());
                PriceRecord previous = p.timeline == null ? null
                        : p.timeline.resolveRaw(effective.toEpochMilli(), Long.MAX_VALUE);
                if (previous != null && previous.deleted()) {
                    previous = null;
                }
                require(deleted || previous != null || (delta.unitPrice() != null && delta.taxRate() != null),
                        "unitPrice and taxRate are required for new item " + delta.itemId());
                if (deleted && previous == null) {
                    continue; // nothing to delete
                }
                Instant validTo = delta.validTo() != null ? delta.validTo()
                        : previous != null ? previous.validTo() : Times.OPEN_END;
                PriceRecord record = new PriceRecord(delta.itemId(), 0,
                        delta.unitPrice() != null ? delta.unitPrice() : previous.unitPrice(),
                        delta.taxRate() != null ? delta.taxRate() : previous.taxRate(),
                        delta.markedDown() != null ? delta.markedDown() : previous != null && previous.markedDown(),
                        effective, validTo, createdAt, deleted);
                require(record.unitPrice().signum() >= 0 && record.taxRate().signum() >= 0,
                        "unitPrice and taxRate must be >= 0 for item " + delta.itemId());
                require(record.validTo().isAfter(effective), "validTo must be after effectiveTimestamp for item "
                        + delta.itemId());
                if (previous != null && previous.validFrom().equals(effective) && previous.sameContent(record)
                        && previous.validTo().equals(record.validTo())) {
                    continue; // idempotent replay
                }
                if (previous != null && previous.validFrom().isBefore(effective)) {
                    PriceRecord closed = previous.closedAt(effective, p.nextVersion, createdAt);
                    p.accept(closed);
                    fresh.add(closed);
                }
                PriceRecord opened = new PriceRecord(record.itemId(), p.nextVersion, record.unitPrice(),
                        record.taxRate(), record.markedDown(), effective, validTo, createdAt, deleted);
                p.accept(opened);
                fresh.add(opened);
                applied[0]++;
            }
            if (fresh.isEmpty()) {
                return current;
            }
            store.insertAll(fresh);
            return current.withPrices(current.prices().withRecords(fresh));
        });
        return new IngestionResult(deltas.size(), applied[0], deltas.size() - applied[0], next.generation());
    }

    private static void require(boolean condition, String message) {
        if (!condition) {
            throw new InvalidRequestException(message);
        }
    }

    /** Working view of one item's timeline while a batch is being processed. */
    private static final class Pending {
        Timeline<PriceRecord> timeline;
        long nextVersion;

        Pending(Timeline<PriceRecord> timeline) {
            this.timeline = timeline;
            this.nextVersion = timeline == null ? 1 : timeline.maxVersion() + 1;
        }

        boolean isDuplicate(PriceRecord r) {
            if (timeline == null) {
                return false;
            }
            for (PriceRecord e : timeline.records()) {
                if (e.version() == r.version() || (e.validFrom().equals(r.validFrom())
                        && e.validTo().equals(r.validTo()) && e.sameContent(r))) {
                    return true;
                }
            }
            return false;
        }

        void accept(PriceRecord r) {
            timeline = timeline == null ? Timeline.of(List.of(r)) : timeline.plus(List.of(r));
            nextVersion = Math.max(nextVersion, r.version() + 1);
        }
    }
}
