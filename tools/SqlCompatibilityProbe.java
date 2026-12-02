import com.alibaba.druid.DbType;
import com.alibaba.druid.sql.SQLUtils;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.icbc.val.infrastructure.lineage.sql.DruidValueLineageDecider;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;

/** Offline, read-only comparison of the same SQL/target pairs used by Python V6. */
public final class SqlCompatibilityProbe {
    public static void main(String[] args) throws Exception {
        ObjectMapper json = new ObjectMapper();
        DruidValueLineageDecider decider = new DruidValueLineageDecider();
        try (var input = Files.newBufferedReader(Path.of(args[0]));
             var output = Files.newBufferedWriter(Path.of(args[1]))) {
            String line;
            while ((line = input.readLine()) != null) {
                Map<String, Object> row = json.readValue(line, new TypeReference<>() {});
                @SuppressWarnings("unchecked") Map<String, Object> logic = (Map<String, Object>) row.get("logic");
                var result = new LinkedHashMap<String, Object>();
                result.put("id", row.get("id"));
                var decision = decider.assessLogic((String) row.get("target"), logic);
                result.putAll(decision.toMap());
                if (decision.reason().equals("parse_failed")) {
                    for (DbType dialect : new DbType[]{DbType.postgresql, DbType.oracle}) {
                        try { SQLUtils.parseStatements((String) logic.get("sql_fragment"), dialect); }
                        catch (RuntimeException error) { result.put(dialect.name(), error.getMessage()); }
                    }
                }
                output.write(json.writeValueAsString(result));
                output.newLine();
            }
        }
    }
}
