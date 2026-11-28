package com.arts.calcengine.index;

import com.arts.calcengine.domain.PromotionDefinition;
import com.arts.calcengine.domain.PromotionRecord;
import com.arts.calcengine.engine.rule.PromotionCompiler;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.TreeSet;

/**
 * Immutable promotion index. Every promotionId gets an ordinal and a bitemporal timeline of compiled
 * versions; trigger items/categories map to ordinals so a basket only evaluates relevant promotions.
 */
public final class PromotionIndex {
    public static final PromotionIndex EMPTY = build(List.of());
    private static final int[] NONE = new int[0];

    private final List<PromotionRecord> records;
    private final List<Timeline<CompiledPromotion>> timelines;
    private final Map<String, Integer> ordinalById;
    private final Map<String, int[]> byTriggerItem;
    private final Map<String, int[]> byTriggerCategory;
    private final int[] global;

    private PromotionIndex(List<PromotionRecord> records, List<Timeline<CompiledPromotion>> timelines,
                           Map<String, Integer> ordinalById, Map<String, int[]> byTriggerItem,
                           Map<String, int[]> byTriggerCategory, int[] global) {
        this.records = records;
        this.timelines = timelines;
        this.ordinalById = ordinalById;
        this.byTriggerItem = byTriggerItem;
        this.byTriggerCategory = byTriggerCategory;
        this.global = global;
    }

    public static PromotionIndex build(Collection<PromotionRecord> records) {
        Map<String, List<CompiledPromotion>> grouped = new TreeMap<>();
        for (PromotionRecord r : records) {
            grouped.computeIfAbsent(r.promotionId(), k -> new ArrayList<>())
                    .add(new CompiledPromotion(r, PromotionCompiler.compile(r)));
        }
        List<Timeline<CompiledPromotion>> timelines = new ArrayList<>(grouped.size());
        Map<String, Integer> ordinals = new HashMap<>();
        Map<String, TreeSet<Integer>> items = new HashMap<>();
        Map<String, TreeSet<Integer>> categories = new HashMap<>();
        TreeSet<Integer> global = new TreeSet<>();
        for (Map.Entry<String, List<CompiledPromotion>> e : grouped.entrySet()) {
            int ordinal = timelines.size();
            ordinals.put(e.getKey(), ordinal);
            timelines.add(Timeline.of(e.getValue()));
            for (CompiledPromotion cp : e.getValue()) {
                if (cp.deleted()) {
                    continue;
                }
                PromotionDefinition.Qualification q = cp.record().definition().qualification();
                if (q.triggerItemIds().isEmpty() && q.triggerCategoryIds().isEmpty()) {
                    global.add(ordinal);
                }
                for (String item : q.triggerItemIds()) {
                    items.computeIfAbsent(item, k -> new TreeSet<>()).add(ordinal);
                }
                for (String cat : q.triggerCategoryIds()) {
                    categories.computeIfAbsent(cat, k -> new TreeSet<>()).add(ordinal);
                }
            }
        }
        return new PromotionIndex(List.copyOf(records), List.copyOf(timelines), ordinals,
                freeze(items), freeze(categories), toArray(global));
    }

    private static Map<String, int[]> freeze(Map<String, TreeSet<Integer>> src) {
        Map<String, int[]> out = new HashMap<>(src.size() * 2);
        src.forEach((k, v) -> out.put(k, toArray(v)));
        return out;
    }

    private static int[] toArray(TreeSet<Integer> set) {
        return set.stream().mapToInt(Integer::intValue).toArray();
    }

    public PromotionIndex withRecords(Collection<PromotionRecord> added) {
        if (added.isEmpty()) {
            return this;
        }
        List<PromotionRecord> all = new ArrayList<>(records.size() + added.size());
        all.addAll(records);
        all.addAll(added);
        return build(all);
    }

    public int size() {
        return timelines.size();
    }

    public Timeline<CompiledPromotion> timeline(int ordinal) {
        return timelines.get(ordinal);
    }

    public Timeline<CompiledPromotion> timeline(String promotionId) {
        Integer o = ordinalById.get(promotionId);
        return o == null ? null : timelines.get(o);
    }

    public int[] byTriggerItem(String itemId) {
        return byTriggerItem.getOrDefault(itemId, NONE);
    }

    public int[] byTriggerCategory(String categoryId) {
        return categoryId == null ? NONE : byTriggerCategory.getOrDefault(categoryId, NONE);
    }

    public int[] global() {
        return global;
    }

    public List<PromotionRecord> records() {
        return records;
    }
}
