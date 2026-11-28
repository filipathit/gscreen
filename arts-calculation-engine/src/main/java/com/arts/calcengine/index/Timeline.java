package com.arts.calcengine.index;

import com.arts.calcengine.domain.BitemporalRecord;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * Immutable bitemporal timeline of all versions of one key, sorted by {@code validFrom}.
 * Lookup is a binary search on {@code validFrom} (O(log n)) followed by a backwards scan that
 * stops as soon as no earlier record can still cover the timestamp (prefix maximum of validTo).
 */
public final class Timeline<T extends BitemporalRecord> {
    private static final Comparator<BitemporalRecord> ORDER =
            Comparator.comparing(BitemporalRecord::validFrom).thenComparingLong(BitemporalRecord::version);

    private final List<T> records;
    private final long[] validFrom;
    private final long[] validTo;
    private final long[] createdAt;
    private final long[] prefixMaxValidTo;
    private final long maxVersion;

    private Timeline(List<T> sorted) {
        this.records = sorted;
        int n = sorted.size();
        validFrom = new long[n];
        validTo = new long[n];
        createdAt = new long[n];
        prefixMaxValidTo = new long[n];
        long max = 0;
        long running = Long.MIN_VALUE;
        for (int i = 0; i < n; i++) {
            T r = sorted.get(i);
            validFrom[i] = r.validFrom().toEpochMilli();
            validTo[i] = r.validTo().toEpochMilli();
            createdAt[i] = r.createdAt().toEpochMilli();
            running = Math.max(running, validTo[i]);
            prefixMaxValidTo[i] = running;
            max = Math.max(max, r.version());
        }
        maxVersion = max;
    }

    public static <T extends BitemporalRecord> Timeline<T> of(List<T> records) {
        List<T> copy = new ArrayList<>(records);
        copy.sort(ORDER);
        return new Timeline<>(List.copyOf(copy));
    }

    public Timeline<T> plus(List<T> more) {
        List<T> all = new ArrayList<>(records.size() + more.size());
        all.addAll(records);
        all.addAll(more);
        return of(all);
    }

    /**
     * Highest version with {@code validFrom <= t < validTo} and {@code createdAt <= reference},
     * including tombstones.
     */
    public T resolveRaw(long t, long reference) {
        int lo = 0;
        int hi = validFrom.length - 1;
        int pos = -1;
        while (lo <= hi) {
            int mid = (lo + hi) >>> 1;
            if (validFrom[mid] <= t) {
                pos = mid;
                lo = mid + 1;
            } else {
                hi = mid - 1;
            }
        }
        T best = null;
        long bestVersion = Long.MIN_VALUE;
        for (int i = pos; i >= 0 && prefixMaxValidTo[i] > t; i--) {
            if (validTo[i] > t && createdAt[i] <= reference) {
                T r = records.get(i);
                if (r.version() > bestVersion) {
                    bestVersion = r.version();
                    best = r;
                }
            }
        }
        return best;
    }

    /** Like {@link #resolveRaw} but a tombstone resolves to {@code null}. */
    public T resolve(long t, long reference) {
        T r = resolveRaw(t, reference);
        return r == null || r.deleted() ? null : r;
    }

    public List<T> records() {
        return records;
    }

    public long maxVersion() {
        return maxVersion;
    }
}
