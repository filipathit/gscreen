package com.arts.calcengine.ingestion;

import com.arts.calcengine.api.dto.IngestionDtos.IngestionResult;
import com.arts.calcengine.api.dto.IngestionDtos.PriceBulkItem;
import com.arts.calcengine.api.dto.IngestionDtos.PriceDelta;

import java.util.List;

/** Transport-neutral ingestion port: used by the REST controller today, by a message consumer later. */
public interface PriceIngestionService {
    IngestionResult bulkLoad(List<PriceBulkItem> items, boolean replaceAll);

    IngestionResult applyDeltas(List<PriceDelta> deltas);
}
