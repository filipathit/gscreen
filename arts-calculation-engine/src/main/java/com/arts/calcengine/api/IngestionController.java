package com.arts.calcengine.api;

import com.arts.calcengine.api.dto.IngestionDtos.IngestionResult;
import com.arts.calcengine.api.dto.IngestionDtos.PriceBulkItem;
import com.arts.calcengine.api.dto.IngestionDtos.PriceDelta;
import com.arts.calcengine.api.dto.IngestionDtos.PromotionBulkItem;
import com.arts.calcengine.api.dto.IngestionDtos.PromotionDelta;
import com.arts.calcengine.ingestion.PriceIngestionService;
import com.arts.calcengine.ingestion.PromotionIngestionService;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/** Thin REST adapter over the ingestion ports. Delta endpoints accept one object or an array. */
@RestController
@RequestMapping("/api/v1/ingestion")
public class IngestionController {
    private final PriceIngestionService prices;
    private final PromotionIngestionService promotions;

    public IngestionController(PriceIngestionService prices, PromotionIngestionService promotions) {
        this.prices = prices;
        this.promotions = promotions;
    }

    @PostMapping("/prices/bulk")
    public IngestionResult bulkPrices(@RequestBody List<PriceBulkItem> items,
                                      @RequestParam(defaultValue = "false") boolean replaceAll) {
        return prices.bulkLoad(items, replaceAll);
    }

    @PostMapping("/prices/delta")
    public IngestionResult deltaPrices(@RequestBody List<PriceDelta> deltas) {
        return prices.applyDeltas(deltas);
    }

    @PostMapping("/promotions/bulk")
    public IngestionResult bulkPromotions(@RequestBody List<PromotionBulkItem> items,
                                          @RequestParam(defaultValue = "false") boolean replaceAll) {
        return promotions.bulkLoad(items, replaceAll);
    }

    @PostMapping("/promotions/delta")
    public IngestionResult deltaPromotions(@RequestBody List<PromotionDelta> deltas) {
        return promotions.applyDeltas(deltas);
    }
}
