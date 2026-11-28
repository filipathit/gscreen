package com.arts.calcengine.ingestion;

import com.arts.calcengine.domain.PromotionRecord;
import com.arts.calcengine.index.PromotionIndex;
import com.arts.calcengine.index.SnapshotHolder;
import com.arts.calcengine.persistence.RecordStores.PriceRecordStore;
import com.arts.calcengine.persistence.RecordStores.PromotionRecordStore;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;

/** Drops records whose validity ended more than 8 days ago (7 days of time travel + 1 day buffer). */
@Service
public class RetentionService {
    public static final Duration RETENTION = Duration.ofDays(8);
    private static final Logger log = LoggerFactory.getLogger(RetentionService.class);

    private final SnapshotHolder snapshots;
    private final PriceRecordStore prices;
    private final PromotionRecordStore promotions;
    private final Clock clock;

    public RetentionService(SnapshotHolder snapshots, PriceRecordStore prices, PromotionRecordStore promotions,
                            Clock clock) {
        this.snapshots = snapshots;
        this.prices = prices;
        this.promotions = promotions;
        this.clock = clock;
    }

    @Scheduled(cron = "${engine.retention.cron:0 30 3 * * *}")
    public int purgeExpired() {
        Instant cutoff = clock.instant().minus(RETENTION);
        int[] removed = new int[1];
        snapshots.update(current -> {
            removed[0] = prices.deleteExpired(cutoff) + promotions.deleteExpired(cutoff);
            if (removed[0] == 0) {
                return current;
            }
            List<PromotionRecord> kept = current.promotions().records().stream()
                    .filter(r -> !r.validTo().isBefore(cutoff)).toList();
            return current.withPrices(current.prices().filtered(r -> !r.validTo().isBefore(cutoff)))
                    .withPromotions(PromotionIndex.build(kept));
        });
        if (removed[0] > 0) {
            log.info("Retention removed {} records with validTo before {}", removed[0], cutoff);
        }
        return removed[0];
    }
}
