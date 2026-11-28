package com.arts.calcengine.api.dto;

import com.arts.calcengine.domain.Enums.MissReason;
import com.arts.calcengine.domain.Enums.RewardType;

import java.math.BigDecimal;
import java.util.List;

public record MissedPromotionResult(String promotionId, String promotionName, String description,
                                    RewardType rewardType, MissReason missReason, Integer missingQuantity,
                                    BigDecimal missingAmount, List<String> eligibleRedemptionItemIds,
                                    List<String> eligibleCategories, BigDecimal potentialDiscountPreview,
                                    Integer potentialPointsPreview) {
}
