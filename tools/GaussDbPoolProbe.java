import com.icbc.val.infrastructure.config.LineageStorageConfig;
import com.alibaba.druid.pool.DruidDataSource;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.file.Path;
import java.util.LinkedHashMap;

/** Read-only verification of the actual physical connection timeout. Credentials arrive on stdin. */
public final class GaussDbPoolProbe {
    public static void main(String[] args) throws Exception {
        ObjectMapper mapper = new ObjectMapper();
        var config = mapper.readTree(System.in);
        var result = new LinkedHashMap<String, Object>();
        try (DruidDataSource source = (DruidDataSource) new LineageStorageConfig().lineageDataSource(
                "gaussdb", config.path("jdbc_url").asText(), config.path("username").asText(),
                config.path("password").asText()); var connection = source.getConnection()) {
            connection.setReadOnly(true);
            connection.setAutoCommit(false);
            result.put("physical_network_timeout_millis", connection.getNetworkTimeout());
            result.put("pool_socket_timeout_millis", source.getSocketTimeout());
            try (var statement = connection.createStatement()) {
                statement.setQueryTimeout(20);
                long start = System.nanoTime();
                try (var rows = statement.executeQuery("SELECT pg_sleep(11)")) {
                    if (!rows.next()) throw new IllegalStateException("Probe returned no row");
                }
                result.put("read_only_sleep_seconds", (System.nanoTime() - start) / 1_000_000_000d);
            } finally { connection.rollback(); }
        }
        result.put("verified", result.get("physical_network_timeout_millis").equals(0));
        mapper.writerWithDefaultPrettyPrinter().writeValue(Path.of(args[0]).toFile(), result);
    }
}
