package com.arts.calcengine.persistence;

import com.arts.calcengine.domain.PriceRecord;
import com.arts.calcengine.persistence.RecordStores.PriceRecordStore;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;

@Repository
public class JdbcPriceRecordStore implements PriceRecordStore {
    static final int BATCH_SIZE = 1000;
    private static final String INSERT = "INSERT INTO price_record (item_id, version, unit_price, tax_rate, "
            + "marked_down, valid_from, valid_to, created_at, deleted) VALUES (?,?,?,?,?,?,?,?,?)";

    private final JdbcTemplate jdbc;

    public JdbcPriceRecordStore(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    @Transactional
    public void insertAll(List<PriceRecord> records) {
        jdbc.batchUpdate(INSERT, records, BATCH_SIZE, (ps, r) -> {
            ps.setString(1, r.itemId());
            ps.setLong(2, r.version());
            ps.setBigDecimal(3, r.unitPrice());
            ps.setBigDecimal(4, r.taxRate());
            ps.setBoolean(5, r.markedDown());
            ps.setObject(6, utc(r.validFrom()));
            ps.setObject(7, utc(r.validTo()));
            ps.setObject(8, utc(r.createdAt()));
            ps.setBoolean(9, r.deleted());
        });
    }

    @Override
    public List<PriceRecord> loadAll() {
        return jdbc.query("SELECT item_id, version, unit_price, tax_rate, marked_down, valid_from, valid_to, "
                        + "created_at, deleted FROM price_record",
                (rs, n) -> new PriceRecord(rs.getString(1), rs.getLong(2), rs.getBigDecimal(3), rs.getBigDecimal(4),
                        rs.getBoolean(5), rs.getObject(6, OffsetDateTime.class).toInstant(),
                        rs.getObject(7, OffsetDateTime.class).toInstant(),
                        rs.getObject(8, OffsetDateTime.class).toInstant(), rs.getBoolean(9)));
    }

    @Override
    @Transactional
    public int deleteExpired(Instant cutoff) {
        return jdbc.update("DELETE FROM price_record WHERE valid_to < ?", utc(cutoff));
    }

    @Override
    @Transactional
    public void deleteAll() {
        jdbc.update("DELETE FROM price_record");
    }

    static OffsetDateTime utc(Instant i) {
        return i.atOffset(ZoneOffset.UTC);
    }
}
