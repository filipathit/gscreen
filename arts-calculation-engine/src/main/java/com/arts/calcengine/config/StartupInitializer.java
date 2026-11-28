package com.arts.calcengine.config;

import com.arts.calcengine.domain.PriceRecord;
import com.arts.calcengine.domain.PromotionRecord;
import com.arts.calcengine.index.EngineSnapshot;
import com.arts.calcengine.index.PriceIndex;
import com.arts.calcengine.index.PromotionIndex;
import com.arts.calcengine.index.SnapshotHolder;
import com.arts.calcengine.persistence.RecordStores.PriceRecordStore;
import com.arts.calcengine.persistence.RecordStores.PromotionRecordStore;
import com.arts.calcengine.seed.DataSeeder;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.stereotype.Component;

import java.util.List;

/** Warms the in-memory index from the database at startup and optionally seeds demo data. */
@Component
public class StartupInitializer implements ApplicationRunner {
    private static final Logger log = LoggerFactory.getLogger(StartupInitializer.class);

    private final SnapshotHolder snapshots;
    private final PriceRecordStore prices;
    private final PromotionRecordStore promotions;
    private final DataSeeder seeder;
    private final boolean seedEnabled;

    public StartupInitializer(SnapshotHolder snapshots, PriceRecordStore prices, PromotionRecordStore promotions,
                              DataSeeder seeder, @Value("${engine.seed.enabled:false}") boolean seedEnabled) {
        this.snapshots = snapshots;
        this.prices = prices;
        this.promotions = promotions;
        this.seeder = seeder;
        this.seedEnabled = seedEnabled;
    }

    @Override
    public void run(ApplicationArguments args) {
        List<PriceRecord> priceRecords = prices.loadAll();
        List<PromotionRecord> promotionRecords = promotions.loadAll();
        snapshots.update(current -> new EngineSnapshot(PriceIndex.build(priceRecords),
                PromotionIndex.build(promotionRecords), current.generation() + 1));
        log.info("Index loaded: {} price records, {} promotion records", priceRecords.size(),
                promotionRecords.size());
        if (seedEnabled && priceRecords.isEmpty() && promotionRecords.isEmpty()) {
            seeder.seed();
        }
    }
}
