package com.arts.calcengine.api.dto;

import com.arts.calcengine.domain.Enums.CalculationBase;
import com.arts.calcengine.domain.Enums.RewardType;

import java.math.BigDecimal;
import java.util.List;

/** Audit trail entry for one application of a promotion on a line or on the transaction. */
public record RetailPriceModifier(int sequenceNumber, String promotionId, long promotionVersion,
                                  RewardType rewardType, String description, BigDecimal amount,
                                  Integer pointsAwarded, CalculationBase calculationBase, int applicationIndex,
                                  List<Integer> triggerLineItemNumbers) {
}
