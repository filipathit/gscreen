package com.arts.calcengine.index;

import java.util.HashMap;
import java.util.Map;
import java.util.function.Consumer;

/**
 * Immutable hash map split into fixed shards. An update copies only the shards it touches, so a
 * single-key change on a map with millions of entries copies a few thousand entries instead of all.
 */
public final class ShardedMap<V> {
    private static final int SHARD_BITS = 10;
    private static final int SHARDS = 1 << SHARD_BITS;
    @SuppressWarnings("rawtypes")
    private static final ShardedMap EMPTY = new ShardedMap<>(new Map[SHARDS], 0);

    private final Map<String, V>[] shards;
    private final int size;

    private ShardedMap(Map<String, V>[] shards, int size) {
        this.shards = shards;
        this.size = size;
    }

    @SuppressWarnings("unchecked")
    public static <V> ShardedMap<V> empty() {
        return EMPTY;
    }

    /** Uses the high bits of a scrambled hash so shard choice is independent of HashMap bucket choice. */
    private static int shard(String key) {
        return (key.hashCode() * 0x9E3779B9) >>> (32 - SHARD_BITS);
    }

    public V get(String key) {
        Map<String, V> m = shards[shard(key)];
        return m == null ? null : m.get(key);
    }

    public ShardedMap<V> withAll(Map<String, V> changes) {
        if (changes.isEmpty()) {
            return this;
        }
        Map<String, V>[] next = shards.clone();
        boolean[] copied = new boolean[SHARDS];
        int newSize = size;
        for (Map.Entry<String, V> e : changes.entrySet()) {
            int s = shard(e.getKey());
            if (!copied[s]) {
                next[s] = next[s] == null ? new HashMap<>() : new HashMap<>(next[s]);
                copied[s] = true;
            }
            if (next[s].put(e.getKey(), e.getValue()) == null) {
                newSize++;
            }
        }
        return new ShardedMap<>(next, newSize);
    }

    public void forEachValue(Consumer<V> action) {
        for (Map<String, V> m : shards) {
            if (m != null) {
                m.values().forEach(action);
            }
        }
    }

    public int size() {
        return size;
    }
}
