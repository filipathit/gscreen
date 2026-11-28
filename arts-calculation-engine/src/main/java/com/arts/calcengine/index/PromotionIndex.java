package com.arts.calcengine.index;

import com.arts.calcengine.domain.PromotionDefinition;
import com.arts.calcengine.domain.PromotionRecord;
import com.arts.calcengine.engine.rule.ItemSelector;
import com.arts.calcengine.engine.rule.PromotionCompiler;
import com.arts.calcengine.engine.rule.PromotionRule;
import com.arts.calcengine.engine.rule.Redemptions;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;
import java.util.function.Predicate;

/**
 * Immutable promotion index, built for millions of promotions of which only a handful matter to any
 * one basket. Every promotion version is filed under its most selective key:
 * <ol>
 *   <li>customer-bound (personal coupon / personal offer): by customerId;</li>
 *   <li>otherwise coupon-bound: by coupon code;</li>
 *   <li>otherwise by trigger item/category;</li>
 *   <li>otherwise by target item/category;</li>
 *   <li>otherwise "global" (basket-wide rules), evaluated for every basket.</li>
 * </ol>
 * Updates are copy-on-write per shard, so a delta does not rebuild or copy the whole index.
 */
public final class PromotionIndex {
    private static final String[] NONE = new String[0];
    public static final PromotionIndex EMPTY = new PromotionIndex(ShardedMap.empty(), ShardedMap.empty(),
            ShardedMap.empty(), ShardedMap.empty(), ShardedMap.empty(), NONE, 0);

    private final ShardedMap<Timeline<CompiledPromotion>> byId;
    private final ShardedMap<String[]> byItem;
    private final ShardedMap<String[]> byCategory;
    private final ShardedMap<String[]> byCoupon;
    private final ShardedMap<String[]> byCustomer;
    private final String[] global;
    private final int recordCount;

    private PromotionIndex(ShardedMap<Timeline<CompiledPromotion>> byId, ShardedMap<String[]> byItem,
                           ShardedMap<String[]> byCategory, ShardedMap<String[]> byCoupon,
                           ShardedMap<String[]> byCustomer, String[] global, int recordCount) {
        this.byId = byId;
        this.byItem = byItem;
        this.byCategory = byCategory;
        this.byCoupon = byCoupon;
        this.byCustomer = byCustomer;
        this.global = global;
        this.recordCount = recordCount;
    }

    public static PromotionIndex build(Collection<PromotionRecord> records) {
        return EMPTY.withRecords(records);
    }

    public PromotionIndex withRecords(Collection<PromotionRecord> added) {
        if (added.isEmpty()) {
            return this;
        }
        Map<String, List<CompiledPromotion>> grouped = new HashMap<>(added.size() * 2);
        Map<String, List<String>> items = new HashMap<>();
        Map<String, List<String>> categories = new HashMap<>();
        Map<String, List<String>> coupons = new HashMap<>();
        Map<String, List<String>> customers = new HashMap<>();
        List<String> globals = new ArrayList<>();
        for (PromotionRecord r : added) {
            CompiledPromotion cp = new CompiledPromotion(r, PromotionCompiler.compile(r));
            grouped.computeIfAbsent(r.promotionId(), k -> new ArrayList<>(1)).add(cp);
            if (r.deleted()) {
                continue;
            }
            String id = r.promotionId();
            PromotionDefinition.Qualification q = r.definition().qualification();
            ItemSelector selector = selectorFor(cp.rule());
            if (q.customerId() != null) {
                file(customers, q.customerId(), id);
            } else if (q.couponCode() != null) {
                file(coupons, q.couponCode(), id);
            } else if (selector != null) {
                for (String item : selector.itemIds()) {
                    file(items, item, id);
                }
                for (String category : selector.categoryIds()) {
                    file(categories, category, id);
                }
            } else {
                globals.add(id);
            }
        }
        Map<String, Timeline<CompiledPromotion>> timelines = new HashMap<>(grouped.size() * 2);
        for (Map.Entry<String, List<CompiledPromotion>> e : grouped.entrySet()) {
            Timeline<CompiledPromotion> existing = byId.get(e.getKey());
            timelines.put(e.getKey(), existing == null ? Timeline.of(e.getValue()) : existing.plus(e.getValue()));
        }
        return new PromotionIndex(byId.withAll(timelines), merge(byItem, items), merge(byCategory, categories),
                merge(byCoupon, coupons), merge(byCustomer, customers), union(global, globals),
                recordCount + added.size());
    }

    /** Trigger selector if there is one, else the target selector of line-bound rewards, else null. */
    private static ItemSelector selectorFor(PromotionRule rule) {
        if (!rule.triggerSelector.isEmpty()) {
            return rule.triggerSelector;
        }
        boolean lineBound = rule.redemption instanceof Redemptions.LineDiscount
                || rule.redemption instanceof Redemptions.PointsPerAmount
                || rule.redemption instanceof Redemptions.PointsMultiplier;
        return lineBound && !rule.targetSelector.isEmpty() ? rule.targetSelector : null;
    }

    private static void file(Map<String, List<String>> map, String key, String promotionId) {
        map.computeIfAbsent(key, k -> new ArrayList<>(1)).add(promotionId);
    }

    private static ShardedMap<String[]> merge(ShardedMap<String[]> index, Map<String, List<String>> additions) {
        if (additions.isEmpty()) {
            return index;
        }
        Map<String, String[]> changes = new HashMap<>(additions.size() * 2);
        for (Map.Entry<String, List<String>> e : additions.entrySet()) {
            changes.put(e.getKey(), union(index.get(e.getKey()), e.getValue()));
        }
        return index.withAll(changes);
    }

    private static String[] union(String[] existing, List<String> additions) {
        if (additions.isEmpty()) {
            return existing;
        }
        if ((existing == null || existing.length == 0) && additions.size() == 1) {
            return new String[]{additions.get(0)};
        }
        TreeSet<String> all = new TreeSet<>(additions);
        if (existing != null) {
            all.addAll(List.of(existing));
        }
        return all.toArray(String[]::new);
    }

    public PromotionIndex filtered(Predicate<PromotionRecord> keep) {
        List<PromotionRecord> kept = new ArrayList<>(recordCount);
        forEachRecord(r -> {
            if (keep.test(r)) {
                kept.add(r);
            }
        });
        return kept.size() == recordCount ? this : build(kept);
    }

    public void forEachRecord(java.util.function.Consumer<PromotionRecord> action) {
        byId.forEachValue(tl -> {
            for (CompiledPromotion cp : tl.records()) {
                action.accept(cp.record());
            }
        });
    }

    public Timeline<CompiledPromotion> timeline(String promotionId) {
        return byId.get(promotionId);
    }

    /** Promotion ids filed under this item (as trigger, or as target when there is no trigger). */
    public String[] byItem(String itemId) {
        String[] ids = byItem.get(itemId);
        return ids == null ? NONE : ids;
    }

    public String[] byCategory(String categoryId) {
        String[] ids = categoryId == null ? null : byCategory.get(categoryId);
        return ids == null ? NONE : ids;
    }

    public String[] byCoupon(String couponCode) {
        String[] ids = byCoupon.get(couponCode);
        return ids == null ? NONE : ids;
    }

    public String[] byCustomer(String customerId) {
        String[] ids = customerId == null ? null : byCustomer.get(customerId);
        return ids == null ? NONE : ids;
    }

    public String[] global() {
        return global;
    }

    /** Number of distinct promotions. */
    public int size() {
        return byId.size();
    }

    public int recordCount() {
        return recordCount;
    }
}
