package com.arts.calcengine.domain;

import java.time.Instant;
import java.time.temporal.ChronoUnit;

public final class Times {
    /** Sentinel for an open-ended validity window. */
    public static final Instant OPEN_END = Instant.parse("9999-12-31T00:00:00Z");

    private Times() {
    }

    public static Instant millis(Instant i) {
        return i == null ? null : i.truncatedTo(ChronoUnit.MILLIS);
    }
}
