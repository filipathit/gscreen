package com.arts.calcengine.engine.rule;

import com.arts.calcengine.domain.Enums.RewardType;
import com.arts.calcengine.engine.EvaluationContext;

/** Reward strategy: decides on which order lines and how the reward of one application lands. */
public interface RedemptionCondition {
    int PHASE_LINE_DISCOUNT = 0;
    int PHASE_TRANSACTION_DISCOUNT = 1;
    int PHASE_BASE_POINTS = 2;
    int PHASE_BONUS_POINTS = 3;

    RewardType rewardType();

    /** Evaluation phase; later phases see the result of earlier ones (points are based on net amounts). */
    int phase();

    /** Whether redeeming uses up reward units, so that repetition terminates by itself. */
    boolean consumesUnits();

    /** Applies one application. Returns false when nothing could be redeemed (trigger is rolled back). */
    boolean redeem(EvaluationContext ctx, RuleState st, int applicationIndex);
}
