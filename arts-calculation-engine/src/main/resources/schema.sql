CREATE TABLE IF NOT EXISTS price_record (
    item_id     VARCHAR(64)              NOT NULL,
    version     BIGINT                   NOT NULL,
    unit_price  DECIMAL(19, 4)           NOT NULL,
    tax_rate    DECIMAL(7, 4)            NOT NULL,
    marked_down BOOLEAN                  NOT NULL,
    valid_from  TIMESTAMP WITH TIME ZONE NOT NULL,
    valid_to    TIMESTAMP WITH TIME ZONE NOT NULL,
    created_at  TIMESTAMP WITH TIME ZONE NOT NULL,
    deleted     BOOLEAN                  NOT NULL,
    PRIMARY KEY (item_id, version)
);
CREATE INDEX IF NOT EXISTS idx_price_record_valid_to ON price_record (valid_to);

CREATE TABLE IF NOT EXISTS promotion_record (
    promotion_id VARCHAR(64)              NOT NULL,
    version      BIGINT                   NOT NULL,
    definition   VARCHAR(32000)           NOT NULL,
    valid_from   TIMESTAMP WITH TIME ZONE NOT NULL,
    valid_to     TIMESTAMP WITH TIME ZONE NOT NULL,
    created_at   TIMESTAMP WITH TIME ZONE NOT NULL,
    deleted      BOOLEAN                  NOT NULL,
    PRIMARY KEY (promotion_id, version)
);
CREATE INDEX IF NOT EXISTS idx_promotion_record_valid_to ON promotion_record (valid_to);
