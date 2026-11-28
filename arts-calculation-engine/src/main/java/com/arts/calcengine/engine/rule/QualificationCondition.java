package com.arts.calcengine.engine.rule;

import com.arts.calcengine.engine.EvaluationContext;

/** Trigger strategy: decides whether the basket (still) qualifies and consumes trigger units/value. */
public interface QualificationCondition {
    /** Number of further applications the remaining, unconsumed basket allows. */
    int availableApplications(EvaluationContext ctx, RuleState st);

    /** Consumes the trigger for exactly one application. */
    default void consume(EvaluationContext ctx, RuleState st) {
    }

    /** Whether an application uses up something, i.e. whether repetition terminates by itself. */
    default boolean consumable() {
        return false;
    }
}
