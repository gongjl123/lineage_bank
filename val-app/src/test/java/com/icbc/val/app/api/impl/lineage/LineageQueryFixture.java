package com.icbc.val.app.api.impl.lineage;

import com.icbc.val.domain.model.lineage.*;
import com.icbc.val.domain.model.lineage.catalog.CatalogBundle;
import com.icbc.val.domain.model.lineage.repository.LineageRepository;
import com.icbc.val.infrastructure.lineage.converter.LineageDocumentConverter;
import com.icbc.val.infrastructure.lineage.parser.LineageJsonParser;
import com.icbc.val.infrastructure.lineage.sql.DruidValueLineageDecider;
import com.icbc.val.infrastructure.lineage.validator.LineageSchemaValidator;
import com.icbc.val.infrastructure.lineage.validator.LineageSemanticValidator;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/** 查询测试只模拟仓储加载；解析和图计算使用真实实现，不创建数据库。 */
final class LineageQueryFixture {
    private LineageQueryFixture() {
        throw new IllegalStateException("Utility class");
    }

    static LineageServiceImpl store(List<ImportFile> files, CatalogBundle catalog) {
        var converter = new LineageDocumentConverter(new LineageJsonParser(), new LineageSchemaValidator(), new LineageSemanticValidator());
        var documents = new ArrayList<LineageStoredDocumentDO>();
        for (var file : files) {
            var normalized = converter.parseAndNormalize(file.content(), file.filename(), file.line());
            var document = normalized.document();
            String line = file.scope() == null ? file.line().code() : file.scope().key();
            String id = line + ":" + document.datasetId();
            var metadata = new LinkedHashMap<>(document.metadata());
            metadata.put("business_line", line);
            if (file.scope() != null) {
                metadata.put("application", file.scope().application());
                metadata.put("import_schema", file.scope().schema());
                metadata.put("identity_version", 2);
            }
            var stored = new LineageDocumentDO(document.schemaVersion(), id, document.scriptName(), document.derivations(), metadata);
            documents.add(new LineageStoredDocumentDO(id, line, file.filename(), "hash-" + id, normalized.original(),
                    stored, normalized.issues(), Instant.EPOCH));
        }
        var repository = mock(LineageRepository.class);
        when(repository.loadTableNameMapper(any())).thenAnswer(call -> ((java.util.function.Supplier<?>) call.getArgument(0)).get());
        when(repository.loadNameDictionary(any())).thenAnswer(call -> ((java.util.function.Supplier<?>) call.getArgument(0)).get());
        when(repository.loadState(anyBoolean())).thenReturn(new LoadedState(
                new DatabaseRevision("query-test", 1, 1, 1, "published"), documents, catalog));
        return new LineageServiceImpl(repository, converter, new DruidValueLineageDecider(), catalog.mapper(), catalog.dictionary());
    }
}
