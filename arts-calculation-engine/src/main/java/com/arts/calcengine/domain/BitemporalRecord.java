package com.arts.calcengine.domain;

import java.time.Instant;

/**
 * A record with a business validity window ({@code validFrom <= t < validTo}) and a knowledge
 * time ({@code createdAt}). Records are append-only; a higher version supersedes a lower one.
 */
public interface BitemporalRecord {
    String key();

    long version();

    Instant validFrom();

    Instant validTo();

    Instant createdAt();

    boolean deleted();
}
