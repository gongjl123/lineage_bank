package com.icbc.val.infrastructure.lineage.repository.impl;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.icbc.val.common.exception.LineageStorageException;
import com.icbc.val.domain.model.lineage.DatabaseRevision;
import com.icbc.val.domain.model.lineage.catalog.TableNameMapper;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;

final class LiveMappingFingerprint {
    private final String records;
    private final String mappings;
    private final NamedParameterJdbcTemplate jdbc;
    private final boolean sqlite;
    private final ObjectMapper json = new ObjectMapper();
    private DatabaseRevision legacyRevision;
    private String legacyHash;
    private String lastDatabaseDigest;
    private String lastConfigurationHash;

    LiveMappingFingerprint(NamedParameterJdbcTemplate jdbc, String records, String mappings, boolean sqlite) {
        this.jdbc = jdbc;
        this.records = records;
        this.mappings = mappings;
        this.sqlite = sqlite;
    }

    boolean changed(DatabaseRevision revision) {
        String stored = sqlite ? "json_extract(detail,'$.projection_mapping_hash')" : "CAST(detail AS json)->>'projection_mapping_hash'";
        var hashes = jdbc.queryForList("SELECT " + stored + " FROM " + records + " WHERE view_name='mapped' AND kind='MAPPING_SUMMARY'", Map.of(), String.class);
        if (hashes.isEmpty()) {
            return false;
        }
        String published = hashes.get(0);
        if (published == null) {
            published = legacy(revision);
        }
        return !published.equals(current());
    }

    private synchronized String legacy(DatabaseRevision revision) {
        if (!revision.equals(legacyRevision)) {
            String basis = sqlite ? "json_extract(detail,'$.mapping_basis.configuration_fingerprint')" : "CAST(detail AS json)->'mapping_basis'->>'configuration_fingerprint'";
            var values = jdbc.queryForList("SELECT " + basis + " FROM " + records
                    + " WHERE view_name='mapped' AND kind='EVIDENCE' AND (" + basis + ") IS NOT NULL LIMIT 1", Map.of(), String.class);
            legacyHash = values.isEmpty() ? "" : values.get(0);
            legacyRevision = revision;
        }
        return legacyHash;
    }

    private synchronized String current() {
        String digest = null;
        if (!sqlite) {
            digest = jdbc.queryForObject("SELECT md5(COALESCE(string_agg(md5(source_table)||md5(target_table)||md5(source_sheets),'' ORDER BY source_table),'')) FROM " + mappings, Map.of(), String.class);
            if (digest.equals(lastDatabaseDigest)) {
                return lastConfigurationHash;
            }
        }
        var targets = new HashMap<String,String>();
        var sheets = new HashMap<String,Collection<String>>();
        jdbc.query("SELECT source_table,target_table,source_sheets FROM " + mappings, Map.of(), rows -> {
            String source = rows.getString(1);
            targets.put(source, rows.getString(2));
            try {
                sheets.put(source, json.readValue(rows.getString(3), new TypeReference<List<String>>() {}));
            } catch (java.io.IOException invalid) {
                throw new LineageStorageException("湖表映射来源格式无效", invalid);
            }
        });
        var mapper = new TableNameMapper(targets, sheets, "", "", "database", null);
        lastConfigurationHash = (String) mapper.summary().get("configuration_fingerprint");
        lastDatabaseDigest = digest;
        return lastConfigurationHash;
    }
}
