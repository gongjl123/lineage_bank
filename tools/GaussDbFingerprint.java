import com.icbc.val.app.api.impl.lineage.LineageServiceImpl;
import com.icbc.val.domain.model.lineage.catalog.NameDictionary;
import com.icbc.val.domain.model.lineage.catalog.TableNameMapper;
import com.icbc.val.infrastructure.lineage.converter.LineageDocumentConverter;
import com.icbc.val.infrastructure.lineage.parser.LineageJsonParser;
import com.icbc.val.infrastructure.lineage.repository.impl.LineageRepositoryImpl;
import com.icbc.val.infrastructure.lineage.sql.DruidValueLineageDecider;
import com.icbc.val.infrastructure.lineage.validator.LineageSchemaValidator;
import com.icbc.val.infrastructure.lineage.validator.LineageSemanticValidator;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.postgresql.ds.PGSimpleDataSource;
import java.nio.file.*;
import java.util.*;

/** Read-only full-data content fingerprints using the previously accepted rehearsal implementation. */
public final class GaussDbFingerprint {
    public static void main(String[] args) throws Exception {
        ObjectMapper json = new ObjectMapper();
        var config = json.readTree(System.in);
        PGSimpleDataSource source = new PGSimpleDataSource();
        source.setURL(config.path("jdbc_url").asText());
        source.setUser(config.path("username").asText());
        source.setPassword(config.path("password").asText());
        source.setReadOnly(true); source.setReadOnlyMode("always");
        var repository = com.icbc.val.infrastructure.lineage.local.LineageLocalStorage.open(source,"gaussdb",config.path("schema").asText(),
                json,false,"lineage_",false);
        try (LineageServiceImpl store = new LineageServiceImpl(repository,
                new LineageDocumentConverter(new LineageJsonParser(),new LineageSchemaValidator(),new LineageSemanticValidator()),
                new DruidValueLineageDecider(),TableNameMapper.empty(),NameDictionary.empty())) {
            var method = MemoryWriteRehearsal.class.getDeclaredMethod("fingerprints",LineageServiceImpl.class);
            method.setAccessible(true);
            Map<String,Object> result = new LinkedHashMap<>();
            result.put("documents",store.snapshot().documents().size());
            result.put("raw_stats",store.snapshot().raw().stats());
            result.put("mapped_stats",store.snapshot().mapped().stats());
            result.put("graph_fingerprints",method.invoke(null,store));
            result.put("database_writes_performed",false);
            Files.writeString(Path.of(args[0]),json.writerWithDefaultPrettyPrinter().writeValueAsString(result));
            System.out.println("FULL_CONTENT_FINGERPRINTS_COMPLETE documents="+store.snapshot().documents().size());
        }
    }
}
