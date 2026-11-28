package com.arts.calcengine.ingestion;

import com.arts.calcengine.api.dto.IngestionDtos.IngestionResult;
import com.arts.calcengine.api.dto.IngestionDtos.PromotionBulkItem;
import com.arts.calcengine.api.dto.IngestionDtos.PromotionDelta;

import java.util.List;

/** Transport-neutral ingestion port: used by the REST controller today, by a message consumer later. */
public interface PromotionIngestionService {
    IngestionResult bulkLoad(List<PromotionBulkItem> items, boolean replaceAll);

    IngestionResult applyDeltas(List<PromotionDelta> deltas);
}
