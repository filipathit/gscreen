package com.arts.calcengine.index;

import com.arts.calcengine.domain.PriceRecord;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Predicate;

/** Immutable price index: itemId -> bitemporal timeline. */
public final class PriceIndex {
    public static final PriceIndex EMPTY = new PriceIndex(ShardedMap.empty(), 0);

    private final ShardedMap<Timeline<PriceRecord>> byItem;
    private final int recordCount;

    private PriceIndex(ShardedMap<Timeline<PriceRecord>> byItem, int recordCount) {
        this.byItem = byItem;
        this.recordCount = recordCount;
    }

    public static PriceIndex build(Collection<PriceRecord> records) {
        return EMPTY.withRecords(records);
    }

    public PriceRecord resolve(String itemId, long t, long reference) {
        Timeline<PriceRecord> tl = byItem.get(itemId);
        return tl == null ? null : tl.resolve(t, reference);
    }

    public Timeline<PriceRecord> timeline(String itemId) {
        return byItem.get(itemId);
    }

    /** Copy-on-write: returns a new index; only the timelines (and shards) of touched items are rebuilt. */
    public PriceIndex withRecords(Collection<PriceRecord> added) {
        if (added.isEmpty()) {
            return this;
        }
        Map<String, List<PriceRecord>> grouped = new HashMap<>();
        for (PriceRecord r : added) {
            grouped.computeIfAbsent(r.itemId(), k -> new ArrayList<>(2)).add(r);
        }
        Map<String, Timeline<PriceRecord>> changes = new HashMap<>(grouped.size() * 2);
        for (Map.Entry<String, List<PriceRecord>> e : grouped.entrySet()) {
            Timeline<PriceRecord> existing = byItem.get(e.getKey());
            changes.put(e.getKey(), existing == null ? Timeline.of(e.getValue()) : existing.plus(e.getValue()));
        }
        return new PriceIndex(byItem.withAll(changes), recordCount + added.size());
    }

    public PriceIndex filtered(Predicate<PriceRecord> keep) {
        List<PriceRecord> kept = new ArrayList<>(recordCount);
        byItem.forEachValue(tl -> {
            for (PriceRecord r : tl.records()) {
                if (keep.test(r)) {
                    kept.add(r);
                }
            }
        });
        return kept.size() == recordCount ? this : build(kept);
    }

    public int recordCount() {
        return recordCount;
    }

    public int itemCount() {
        return byItem.size();
    }
}
