import com.icbc.val.app.api.impl.lineage.LineageServiceImpl;
import com.icbc.val.domain.model.lineage.enums.BusinessLine;
import com.icbc.val.domain.model.lineage.LineageDocumentDO;
import com.icbc.val.domain.model.lineage.LineageIssue;
import com.icbc.val.domain.model.lineage.LoadedState;
import com.icbc.val.domain.model.lineage.LineageStoredDocumentDO;
import com.icbc.val.domain.model.lineage.catalog.NameDictionary;
import com.icbc.val.domain.model.lineage.catalog.TableNameMapper;
import com.icbc.val.domain.model.lineage.repository.LineageRepository;
import com.icbc.val.infrastructure.lineage.converter.LineageDocumentConverter;
import com.icbc.val.infrastructure.lineage.parser.LineageJsonParser;
import com.icbc.val.infrastructure.lineage.repository.impl.LineageRepositoryImpl;
import com.icbc.val.infrastructure.lineage.sql.DruidValueLineageDecider;
import com.icbc.val.infrastructure.lineage.validator.LineageSchemaValidator;
import com.icbc.val.infrastructure.lineage.validator.LineageSemanticValidator;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.sqlite.SQLiteConfig;
import org.sqlite.SQLiteDataSource;
import java.lang.reflect.Proxy;
import java.nio.file.*;
import java.util.*;

/** Old-package expected graph from read-only Windows originals and the actual Python input names. */
public final class GaussDbFixtureFingerprint {
    private static LineageRepository fixture(LoadedState state, List<LineageStoredDocumentDO> documents) {
        return (LineageRepository) Proxy.newProxyInstance(LineageRepository.class.getClassLoader(),
                new Class<?>[]{LineageRepository.class}, (proxy, method, arguments) -> switch (method.getName()) {
                    case "loadTableNameMapper" -> state.catalog().mapper();
                    case "loadNameDictionary" -> state.catalog().dictionary();
                    case "initializeCatalog" -> state.revision().catalogVersion();
                    case "loadState" -> new LoadedState(state.revision(), documents, state.catalog());
                    case "close" -> null;
                    default -> throw new UnsupportedOperationException("Read-only fixture: " + method.getName());
                });
    }

    public static void main(String[] args) throws Exception {
        ObjectMapper json = new ObjectMapper();
        var manifest = json.readTree(Path.of(args[1]).toFile());
        SQLiteConfig sqliteConfig = new SQLiteConfig();
        sqliteConfig.setReadOnly(true);
        SQLiteDataSource source = new SQLiteDataSource(sqliteConfig);
        source.setUrl("jdbc:sqlite:" + Path.of(args[0]).toAbsolutePath());
        var repository = com.icbc.val.infrastructure.lineage.local.LineageLocalStorage.open(source, "sqlite", "", json, false, "", false);
        LoadedState state = repository.loadState(true);
        var adapter = new LineageDocumentConverter(new LineageJsonParser(), new LineageSchemaValidator(), new LineageSemanticValidator());
        var normalize = LineageServiceImpl.class.getDeclaredMethod("graphDocument", String.class, LineageDocumentDO.class, String.class);
        var issue = LineageServiceImpl.class.getDeclaredMethod("documentIssue", LineageIssue.class, String.class);
        normalize.setAccessible(true); issue.setAccessible(true);
        List<LineageStoredDocumentDO> expected = new ArrayList<>();
        try (LineageServiceImpl helper = new LineageServiceImpl(fixture(state, List.of()), adapter,
                new DruidValueLineageDecider(), TableNameMapper.empty(), NameDictionary.empty())) {
            for (LineageStoredDocumentDO original : state.documents()) {
                var input = manifest.path(original.id());
                if (input.isMissingNode()) throw new IllegalStateException("Missing fixture input");
                String filename = input.path("filename").asText();
                byte[] bytes = original.originalJsonBytes();
                var parsed = adapter.parseAndNormalize(new String(bytes, java.nio.charset.StandardCharsets.UTF_8),
                        filename, BusinessLine.from(original.line()));
                String id = original.line() + ":" + parsed.document().datasetId();
                if (!id.equals(input.path("id").asText())) throw new IllegalStateException("Unexpected document identity");
                LineageDocumentDO graph = (LineageDocumentDO) normalize.invoke(helper, id, parsed.document(), original.line());
                List<LineageIssue> issues = new ArrayList<>();
                for (LineageIssue item : parsed.issues()) issues.add((LineageIssue) issue.invoke(helper, item, id));
                expected.add(LineageStoredDocumentDO.fromOriginalJson(new com.icbc.val.domain.model.lineage.LineageDocumentIdentityDO(id, original.line(), filename, original.hash()), bytes,
                        graph, issues, original.updatedAt()));
            }
        }
        try (LineageServiceImpl store = new LineageServiceImpl(fixture(state, expected), adapter,
                new DruidValueLineageDecider(), TableNameMapper.empty(), NameDictionary.empty())) {
            var fingerprints = MemoryWriteRehearsal.class.getDeclaredMethod("fingerprints", LineageServiceImpl.class);
            fingerprints.setAccessible(true);
            var result = new LinkedHashMap<String, Object>();
            result.put("documents", expected.size());
            result.put("raw_stats", store.snapshot().raw().stats());
            result.put("mapped_stats", store.snapshot().mapped().stats());
            result.put("graph_fingerprints", fingerprints.invoke(null, store));
            result.put("database_writes_performed", false);
            json.writerWithDefaultPrettyPrinter().writeValue(Path.of(args[2]).toFile(), result);
        }
        repository.close();
    }
}
