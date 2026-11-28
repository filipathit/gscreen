package com.arts.calcengine.ingestion;

import com.arts.calcengine.api.dto.IngestionDtos.IngestionResult;
import com.arts.calcengine.api.dto.IngestionDtos.PromotionBulkItem;
import com.arts.calcengine.api.dto.IngestionDtos.PromotionDelta;
import com.arts.calcengine.domain.Enums.RewardKind;
import com.arts.calcengine.domain.PromotionDefinition;
import com.arts.calcengine.domain.PromotionRecord;
import com.arts.calcengine.domain.Times;
import com.arts.calcengine.engine.CalculationExceptions.InvalidRequestException;
import com.arts.calcengine.index.CompiledPromotion;
import com.arts.calcengine.index.EngineSnapshot;
import com.arts.calcengine.index.PromotionIndex;
import com.arts.calcengine.index.SnapshotHolder;
import com.arts.calcengine.index.Timeline;
import com.arts.calcengine.persistence.RecordStores.PromotionRecordStore;
import org.springframework.stereotype.Service;

import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

@Service
public class DefaultPromotionIngestionService implements PromotionIngestionService {
    private final SnapshotHolder snapshots;
    private final PromotionRecordStore store;
    private final Clock clock;

    public DefaultPromotionIngestionService(SnapshotHolder snapshots, PromotionRecordStore store, Clock clock) {
        this.snapshots = snapshots;
        this.store = store;
        this.clock = clock;
    }

    @Override
    public IngestionResult bulkLoad(List<PromotionBulkItem> items, boolean replaceAll) {
        Instant now = clock.instant();
        int[] applied = new int[1];
        EngineSnapshot next = snapshots.update(current -> {
            PromotionIndex base = replaceAll ? PromotionIndex.EMPTY : current.promotions();
            Map<String, List<PromotionRecord>> byId = new HashMap<>();
            List<PromotionRecord> fresh = new ArrayList<>(items.size());
            for (PromotionBulkItem item : items) {
                require(item != null && item.definition() != null, "definition is required");
                boolean deleted = Boolean.TRUE.equals(item.deleted());
                validate(item.definition(), deleted);
                require(item.validFrom() != null, "validFrom is required for " + item.definition().promotionId());
                List<PromotionRecord> versions = byId.computeIfAbsent(item.definition().promotionId(),
                        k -> versions(base, k));
                Instant createdAt = item.createdAt() != null ? item.createdAt()
                        : item.validFrom().isBefore(now) ? item.validFrom() : now;
                long version = item.version() != null ? item.version() : maxVersion(versions) + 1;
                PromotionRecord record = new PromotionRecord(item.definition().promotionId(), version,
                        item.definition(), item.validFrom(), item.validTo(), createdAt, deleted);
                require(record.validTo().isAfter(record.validFrom()), "validTo must be after validFrom for "
                        + record.promotionId());
                boolean duplicate = false;
                for (PromotionRecord e : versions) {
                    duplicate |= e.version() == version || (e.validFrom().equals(record.validFrom())
                            && e.validTo().equals(record.validTo()) && e.deleted() == deleted
                            && e.definition().equals(record.definition()));
                }
                if (duplicate) {
                    continue; // idempotent replay
                }
                versions.add(record);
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
            return current.withPromotions(base.withRecords(fresh)); // shadow build, then atomic swap
        });
        return new IngestionResult(items.size(), applied[0], items.size() - applied[0], next.generation());
    }

    @Override
    public IngestionResult applyDeltas(List<PromotionDelta> deltas) {
        Instant now = clock.instant();
        int[] applied = new int[1];
        EngineSnapshot next = snapshots.update(current -> {
            Map<String, List<PromotionRecord>> byId = new HashMap<>();
            List<PromotionRecord> fresh = new ArrayList<>(deltas.size() * 2);
            for (PromotionDelta delta : deltas) {
                require(delta != null && delta.definition() != null, "definition is required");
                boolean deleted = Boolean.TRUE.equals(delta.deleted());
                validate(delta.definition(), deleted);
                String id = delta.definition().promotionId();
                require(delta.effectiveTimestamp() != null, "effectiveTimestamp is required for " + id);
                Instant effective = Times.millis(delta.effectiveTimestamp());
                Instant createdAt = delta.createdAt() != null ? delta.createdAt() : now;
                List<PromotionRecord> versions = byId.computeIfAbsent(id, k -> versions(current.promotions(), k));
                PromotionRecord previous = null;
                for (PromotionRecord e : versions) {
                    if (!e.validFrom().isAfter(effective) && e.validTo().isAfter(effective)
                            && (previous == null || e.version() > previous.version())) {
                        previous = e;
                    }
                }
                if (previous != null && previous.deleted()) {
                    previous = null;
                }
                if (deleted && previous == null) {
                    continue; // nothing to delete
                }
                Instant validTo = delta.validTo() != null ? Times.millis(delta.validTo())
                        : previous != null ? previous.validTo() : Times.OPEN_END;
                require(validTo.isAfter(effective), "validTo must be after effectiveTimestamp for " + id);
                PromotionDefinition definition = deleted && delta.definition().reward() == null
                        ? previous.definition() : delta.definition();
                if (previous != null && !deleted && previous.validFrom().equals(effective)
                        && previous.validTo().equals(validTo) && previous.definition().equals(definition)) {
                    continue; // idempotent replay
                }
                long version = maxVersion(versions) + 1;
                if (previous != null && previous.validFrom().isBefore(effective)) {
                    PromotionRecord closed = previous.closedAt(effective, version++, createdAt);
                    versions.add(closed);
                    fresh.add(closed);
                }
                PromotionRecord opened = new PromotionRecord(id, version, definition, effective, validTo,
                        createdAt, deleted);
                versions.add(opened);
                fresh.add(opened);
                applied[0]++;
            }
            if (fresh.isEmpty()) {
                return current;
            }
            store.insertAll(fresh);
            return current.withPromotions(current.promotions().withRecords(fresh));
        });
        return new IngestionResult(deltas.size(), applied[0], deltas.size() - applied[0], next.generation());
    }

    /** Existing versions of one promotion, read from its timeline (no scan over all promotions). */
    private static List<PromotionRecord> versions(PromotionIndex index, String promotionId) {
        List<PromotionRecord> versions = new ArrayList<>(2);
        Timeline<CompiledPromotion> timeline = index.timeline(promotionId);
        if (timeline != null) {
            for (CompiledPromotion cp : timeline.records()) {
                versions.add(cp.record());
            }
        }
        return versions;
    }

    private static long maxVersion(List<PromotionRecord> versions) {
        long max = 0;
        for (PromotionRecord r : versions) {
            max = Math.max(max, r.version());
        }
        return max;
    }

    private static void validate(PromotionDefinition def, boolean deleted) {
        require(def.promotionId() != null && !def.promotionId().isBlank(), "definition.promotionId is required");
        if (deleted) {
            return;
        }
        String id = def.promotionId();
        PromotionDefinition.Reward reward = def.reward();
        require(reward != null && reward.kind() != null, "definition.reward.kind is required for " + id);
        RewardKind kind = reward.kind();
        if (kind == RewardKind.POINTS_FIXED) {
            require(reward.points() != null && reward.points() > 0, "reward.points (> 0) is required for " + id);
        } else if (kind != RewardKind.FREE_ITEM) {
            require(reward.value() != null && reward.value().signum() > 0, "reward.value (> 0) is required for " + id);
        }
        if (kind == RewardKind.PERCENTAGE_DISCOUNT) {
            require(reward.value().compareTo(java.math.BigDecimal.valueOf(100)) <= 0,
                    "reward.value must be <= 100 for " + id);
        }
        require(reward.maxRedemptionQuantity() == null || reward.maxRedemptionQuantity() > 0,
                "reward.maxRedemptionQuantity must be > 0 for " + id);
        PromotionDefinition.Qualification q = def.qualification();
        require(q.minQuantity() == null || q.minQuantity() > 0, "qualification.minQuantity must be > 0 for " + id);
        require(q.minSpendAmount() == null || q.minSpendAmount().signum() >= 0,
                "qualification.minSpendAmount must be >= 0 for " + id);
        require(def.maxApplicationsPerTransaction() == null || def.maxApplicationsPerTransaction() > 0,
                "maxApplicationsPerTransaction must be > 0 for " + id);
    }

    private static void require(boolean condition, String message) {
        if (!condition) {
            throw new InvalidRequestException(message);
        }
    }
}
