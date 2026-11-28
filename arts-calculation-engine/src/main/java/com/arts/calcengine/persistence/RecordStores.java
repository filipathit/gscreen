package com.arts.calcengine.persistence;

import com.arts.calcengine.domain.PriceRecord;
import com.arts.calcengine.domain.PromotionRecord;

import java.time.Instant;
import java.util.List;

/** Persistence ports for the append-only bitemporal record tables. */
public final class RecordStores {
    private RecordStores() {
    }

    public interface PriceRecordStore {
        void insertAll(List<PriceRecord> records);

        List<PriceRecord> loadAll();

        /** Removes records whose validity ended before {@code cutoff}. */
        int deleteExpired(Instant cutoff);

        void deleteAll();
    }

    public interface PromotionRecordStore {
        void insertAll(List<PromotionRecord> records);

        List<PromotionRecord> loadAll();

        int deleteExpired(Instant cutoff);

        void deleteAll();
    }
}
