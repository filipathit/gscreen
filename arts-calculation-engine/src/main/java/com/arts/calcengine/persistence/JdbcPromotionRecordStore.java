package com.arts.calcengine.persistence;

import com.arts.calcengine.domain.PromotionDefinition;
import com.arts.calcengine.domain.PromotionRecord;
import com.arts.calcengine.persistence.RecordStores.PromotionRecordStore;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.List;

import static com.arts.calcengine.persistence.JdbcPriceRecordStore.utc;

/** Stores the promotion definition as a JSON document next to its bitemporal columns. */
@Repository
public class JdbcPromotionRecordStore implements PromotionRecordStore {
    private static final String INSERT = "INSERT INTO promotion_record (promotion_id, version, definition, "
            + "valid_from, valid_to, created_at, deleted) VALUES (?,?,?,?,?,?,?)";

    private final JdbcTemplate jdbc;
    private final ObjectMapper mapper;

    public JdbcPromotionRecordStore(JdbcTemplate jdbc, ObjectMapper mapper) {
        this.jdbc = jdbc;
        this.mapper = mapper;
    }

    @Override
    @Transactional
    public void insertAll(List<PromotionRecord> records) {
        jdbc.batchUpdate(INSERT, records, JdbcPriceRecordStore.BATCH_SIZE, (ps, r) -> {
            ps.setString(1, r.promotionId());
            ps.setLong(2, r.version());
            ps.setString(3, toJson(r.definition()));
            ps.setObject(4, utc(r.validFrom()));
            ps.setObject(5, utc(r.validTo()));
            ps.setObject(6, utc(r.createdAt()));
            ps.setBoolean(7, r.deleted());
        });
    }

    @Override
    public List<PromotionRecord> loadAll() {
        return jdbc.query("SELECT promotion_id, version, definition, valid_from, valid_to, created_at, deleted "
                        + "FROM promotion_record",
                (rs, n) -> new PromotionRecord(rs.getString(1), rs.getLong(2), fromJson(rs.getString(3)),
                        rs.getObject(4, OffsetDateTime.class).toInstant(),
                        rs.getObject(5, OffsetDateTime.class).toInstant(),
                        rs.getObject(6, OffsetDateTime.class).toInstant(), rs.getBoolean(7)));
    }

    @Override
    @Transactional
    public int deleteExpired(Instant cutoff) {
        return jdbc.update("DELETE FROM promotion_record WHERE valid_to < ?", utc(cutoff));
    }

    @Override
    @Transactional
    public void deleteAll() {
        jdbc.update("DELETE FROM promotion_record");
    }

    private String toJson(PromotionDefinition def) {
        try {
            return mapper.writeValueAsString(def);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Cannot serialize promotion " + def.promotionId(), e);
        }
    }

    private PromotionDefinition fromJson(String json) {
        try {
            return mapper.readValue(json, PromotionDefinition.class);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Cannot deserialize promotion definition", e);
        }
    }
}
