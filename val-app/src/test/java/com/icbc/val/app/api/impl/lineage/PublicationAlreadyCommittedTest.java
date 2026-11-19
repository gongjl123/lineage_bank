package com.icbc.val.app.api.impl.lineage;

import com.icbc.val.domain.model.lineage.ImportFile;
import com.icbc.val.domain.model.lineage.catalog.NameDictionary;
import com.icbc.val.domain.model.lineage.catalog.TableNameMapper;
import com.icbc.val.domain.model.lineage.enums.BusinessLine;
import com.icbc.val.infrastructure.lineage.converter.LineageDocumentConverter;
import com.icbc.val.infrastructure.lineage.local.LineageLocalStorage;
import com.icbc.val.infrastructure.lineage.parser.LineageJsonParser;
import com.icbc.val.infrastructure.lineage.sql.DruidValueLineageDecider;
import com.icbc.val.infrastructure.lineage.validator.LineageSchemaValidator;
import com.icbc.val.infrastructure.lineage.validator.LineageSemanticValidator;
import java.util.List;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.sqlite.SQLiteDataSource;
import static org.junit.Assert.*;

public class PublicationAlreadyCommittedTest {
    @Rule public TemporaryFolder temporary = new TemporaryFolder();

    @Test
    public void testCommittedOperationReturnsItsRevisionWithoutPublishingAgain() throws Exception {
        var source = new SQLiteDataSource();
        source.setUrl("jdbc:sqlite:" + temporary.newFile().getAbsolutePath());
        try (var repository = LineageLocalStorage.open(source, "sqlite", "");
                var store =
                        new LineageServiceImpl(
                                repository,
                                new LineageDocumentConverter(
                                        new LineageJsonParser(),
                                        new LineageSchemaValidator(),
                                        new LineageSemanticValidator()),
                                new DruidValueLineageDecider(),
                                TableNameMapper.empty(),
                                NameDictionary.empty())) {
            var file =
                    new ImportFile(
                            BusinessLine.EAST,
                            "once.json",
                            """
                    {"schema_version":"1.0","dataset_id":"once","script_name":"once.sql","derivations":[
                     {"target":"S.OUT::ID","sources":[{"kind":"column","ref":"S.IN::ID","path":"p"}],
                      "transform_logic":{"p":{"expression":"S.IN.ID"}}}]}
                    """);
            store.beginOperation("already-committed");
            try {
                store.importFiles(List.of(file), false);
                var committed = repository.revision();
                var repeated =
                        assertThrows(
                                PublicationAlreadyCommitted.class,
                                () -> store.importFiles(List.of(file), false));
                assertEquals(committed, repeated.revision());
                assertEquals(committed, repository.revision());
                assertEquals(1, repository.loadDocuments().size());
            } finally {
                store.endOperation();
            }
        }
    }
}
