package com.arts.calcengine.engine.rule;

import java.util.Set;

/** Matches order lines by item id or category id. An empty selector matches every line. */
public record ItemSelector(Set<String> itemIds, Set<String> categoryIds) {
    public boolean isEmpty() {
        return itemIds.isEmpty() && categoryIds.isEmpty();
    }

    public boolean matches(String itemId, String categoryId) {
        if (isEmpty()) {
            return true;
        }
        return itemIds.contains(itemId) || (categoryId != null && categoryIds.contains(categoryId));
    }
}
