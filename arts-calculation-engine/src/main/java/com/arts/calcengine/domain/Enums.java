package com.arts.calcengine.domain;

/** Namespace for the small enumerations of the ARTS calculation model. */
public final class Enums {
    private Enums() {
    }

    public enum CalculationMode { CART_PREVIEW, CHECKOUT_SETTLEMENT }

    /** ARTS reward family: monetary price modifier or non-monetary loyalty reward. */
    public enum RewardType { DISCOUNT, LOYALTY_POINTS }

    public enum RewardKind {
        PERCENTAGE_DISCOUNT, FIXED_AMOUNT_DISCOUNT, FREE_ITEM,
        /** Base points: {@code value} points per currency unit of net amount after discounts. */
        POINTS_PER_AMOUNT,
        /** Bonus points: fixed {@code points} per application. */
        POINTS_FIXED,
        /** Bonus points: multiplies the base points of the target lines by {@code value}. */
        POINTS_MULTIPLIER;

        public RewardType rewardType() {
            return ordinal() <= FREE_ITEM.ordinal() ? RewardType.DISCOUNT : RewardType.LOYALTY_POINTS;
        }
    }

    public enum RecurrencePolicy { ONCE_PER_TRANSACTION, REPEATABLE }

    public enum StackabilityPolicy { EXCLUSIVE, CUMULATIVE_CASCADE, CUMULATIVE_ORIGINAL_BASE }

    public enum ConflictResolution { PRIORITY, BEST_DEAL_FOR_CUSTOMER }

    public enum CalculationBase { ORIGINAL_PRICE, DISCOUNTED_PRICE }

    public enum MissReason {
        MISSING_QUALIFICATION_QUANTITY, MISSING_QUALIFICATION_AMOUNT, MISSING_REDEMPTION_ITEM,
        MISSING_COUPON_CODE, EXCLUDED_ITEM
    }
}
