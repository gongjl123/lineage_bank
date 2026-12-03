package com.icbc.val.app.api.impl.lineage;

import com.icbc.val.domain.model.lineage.catalog.NameDictionary;
import com.icbc.val.domain.model.lineage.catalog.TableNameMapper;

import com.icbc.val.infrastructure.lineage.converter.LineageDocumentConverter;
import com.icbc.val.infrastructure.lineage.parser.LineageJsonParser;
import com.icbc.val.infrastructure.lineage.repository.impl.LineageRepositoryImpl;
import com.icbc.val.infrastructure.lineage.sql.DruidValueLineageDecider;
import com.icbc.val.infrastructure.lineage.validator.LineageSchemaValidator;
import com.icbc.val.infrastructure.lineage.validator.LineageSemanticValidator;

import org.sqlite.SQLiteDataSource;

import java.nio.file.Path;

import java.util.Map;

import static org.mockito.Mockito.mock;

final class ImportServiceFixture {
    private ImportServiceFixture() {
        throw new IllegalStateException("Utility class");
    }

    static LineageServiceImpl mockStore(Path database) throws Exception {
        LineageServiceImpl store = mock(LineageServiceImpl.class);
        SQLiteDataSource source = new SQLiteDataSource();
        source.setUrl("jdbc:sqlite:" + database.toAbsolutePath());
        org.mockito.Mockito.when(store.repository()).thenReturn(com.icbc.val.infrastructure.lineage.local.LineageLocalStorage.open(source, "sqlite", ""));
        return store;
    }

    static void await(LineageImportJobServiceImpl jobs, String id) throws InterruptedException {
        for (int attempt = 0; attempt < 500; attempt++) {
            String status = String.valueOf(wire(jobs.get(id)).get("status"));
            if ("succeeded".equals(status) || "failed".equals(status)) {
                return;
            }
            Thread.sleep(10);
        }
        throw new AssertionError("job did not finish");
    }

    static LineageServiceImpl store(Path database) {
        SQLiteDataSource dataSource = new SQLiteDataSource();
        dataSource.setUrl("jdbc:sqlite:" + database.toAbsolutePath());
        LineageRepositoryImpl repository = com.icbc.val.infrastructure.lineage.local.LineageLocalStorage.open(dataSource, "sqlite", "");
        LineageDocumentConverter adapter = new LineageDocumentConverter(new LineageJsonParser(),
                new LineageSchemaValidator(), new LineageSemanticValidator());
        return new LineageServiceImpl(repository, adapter, new DruidValueLineageDecider(),
                TableNameMapper.empty(), NameDictionary.empty());
    }

    static String document(String id) {
        return "{\"schema_version\":\"1.0\",\"dataset_id\":\"" + id
                + "\",\"script_name\":\"sample.sql\",\"derivations\":[{\"target\":\"S.B::X\","
                + "\"sources\":[{\"kind\":\"column\",\"ref\":\"S.A::X\",\"path\":\"p\"}],"
                + "\"transform_logic\":{\"p\":{\"expression\":\"A.X\",\"sql_fragment\":\"SELECT X FROM S.A\"}}}]}";
    }

    /** Compare the HTTP representation, including numeric JSON types, with the legacy assertions. */
    static java.util.Map<String, Object> wire(Object value) {
        try {
            com.fasterxml.jackson.databind.ObjectMapper mapper = new com.fasterxml.jackson.databind.ObjectMapper().findAndRegisterModules();
            return mapper.readValue(mapper.writeValueAsBytes(value), new com.fasterxml.jackson.core.type.TypeReference<java.util.Map<String, Object>>() { });
        } catch (java.io.IOException error) { throw new AssertionError(error); }
    }
}
