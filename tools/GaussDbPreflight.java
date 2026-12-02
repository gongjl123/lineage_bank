import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.*;
import java.time.Instant;
import java.util.*;

/** SELECT-only identity and namespace inspection. Never initializes, migrates or switches a database. */
public final class GaussDbPreflight {
    private static final ObjectMapper JSON = new ObjectMapper();

    public static void main(String[] args) throws Exception {
        if (args.length != 1) throw new IllegalArgumentException("Expected output JSON path");
        Map<String,Object> report = new LinkedHashMap<>();
        report.put("completed_at", Instant.now().toString());
        report.put("connected", false);
        report.put("database_writes_performed", false);
        report.put("primary_standby_switch_performed", false);
        JsonNode input = JSON.readTree(System.in);
        String password = input.path("password").asText("");
        String username = input.path("username").asText("");
        String url = input.path("jdbc_url").asText("");
        int exit = 0;
        try {
            String expectedProduct = input.path("expected_product").asText("GaussDB");
            if (!Set.of("GaussDB", "openGauss").contains(expectedProduct)) {
                throw new IllegalArgumentException("Expected product must be GaussDB or openGauss");
            }
            report.put("expected_product", expectedProduct);
            String driver = input.path("driver_class").asText("org.postgresql.Driver");
            Driver implementation = Class.forName(driver).asSubclass(Driver.class).getDeclaredConstructor().newInstance();
            report.put("driver_class", driver);
            report.put("driver_major_version", implementation.getMajorVersion());
            report.put("driver_minor_version", implementation.getMinorVersion());
            report.put("driver_loaded", true);
            if (input.path("inspect_driver_only").asBoolean(false)) {
                report.put("status", "prepared_without_database_login");
            } else {
                String schema = input.path("schema").asText("");
                String expectedDatabase = input.path("expected_database").asText("");
                if (!schema.matches("[A-Za-z_][A-Za-z0-9_]{0,62}") || expectedDatabase.isBlank()
                        || url.isBlank() || username.isBlank() || password.isBlank()) {
                    throw new IllegalArgumentException("Complete connection, expected database and schema configuration is required");
                }
                Properties properties = new Properties();
                properties.setProperty("user", username);
                properties.setProperty("password", password);
                properties.setProperty("connectTimeout", "5");
                properties.setProperty("socketTimeout", "15");
                properties.setProperty("ApplicationName", "lineage-readonly-preflight");
                Connection opened = implementation.connect(url, properties);
                if (opened == null) throw new SQLException("Configured JDBC driver does not accept the configured URL");
                try (Connection connection = opened) {
                    report.put("connected", true);
                    connection.setReadOnly(true);
                    connection.setAutoCommit(false);
                    try {
                        try (Statement statement = connection.createStatement()) {
                            statement.setQueryTimeout(10);
                            try (ResultSet rows = statement.executeQuery("SELECT version(), current_database(), current_schema(), current_user")) {
                                if (!rows.next()) throw new SQLException("Database identity query returned no row");
                                String version = rows.getString(1);
                                String database = rows.getString(2);
                                report.put("server_version", version);
                                report.put("database", database);
                                report.put("current_schema", rows.getString(3));
                                report.put("current_user", rows.getString(4));
                                String lower = version.toLowerCase(Locale.ROOT);
                                String product = lower.contains("gaussdb") ? "GaussDB"
                                        : lower.contains("opengauss") ? "openGauss"
                                        : lower.contains("postgresql") ? "PostgreSQL" : "unconfirmed";
                                report.put("server_identity", product);
                                report.put("gaussdb_identity_confirmed", product.equals("GaussDB"));
                                report.put("expected_product_matches", product.equals(expectedProduct));
                                report.put("expected_database_matches", database.equals(expectedDatabase));
                                if (!database.equals(expectedDatabase)) {
                                    throw new IllegalStateException("Connected database differs from the explicitly configured expected database");
                                }
                            }
                        }
                        DatabaseMetaData metadata = connection.getMetaData();
                        report.put("jdbc_product_name", metadata.getDatabaseProductName());
                        report.put("jdbc_driver_name", metadata.getDriverName());
                        report.put("jdbc_driver_version", metadata.getDriverVersion());
                        report.put("jdbc_readonly_enabled", connection.isReadOnly());
                        try (Statement statement = connection.createStatement()) {
                            statement.setQueryTimeout(10);
                            try (ResultSet rows = statement.executeQuery("SHOW transaction_read_only")) {
                                if (rows.next()) report.put("transaction_read_only", rows.getString(1));
                            }
                        }
                        boolean visible;
                        try (PreparedStatement statement = connection.prepareStatement(
                                "SELECT schema_name FROM information_schema.schemata WHERE schema_name=?")) {
                            statement.setString(1, schema); statement.setQueryTimeout(10);
                            try (ResultSet rows = statement.executeQuery()) { visible = rows.next(); }
                        }
                        report.put("requested_schema", schema);
                        report.put("requested_schema_visible", visible);
                        if (visible) {
                            try (PreparedStatement statement = connection.prepareStatement(
                                    "SELECT COUNT(*) FROM information_schema.tables WHERE table_schema=?")) {
                                statement.setString(1, schema); statement.setQueryTimeout(10);
                                try (ResultSet rows = statement.executeQuery()) {
                                    if (rows.next()) report.put("visible_tables_in_requested_schema", rows.getLong(1));
                                }
                            }
                        }
                        boolean matches = Boolean.TRUE.equals(report.get("expected_product_matches"));
                        report.put("status", matches
                                ? (expectedProduct.equals("GaussDB") ? "readonly_gaussdb_inspection_complete"
                                   : "readonly_opengauss_inspection_complete")
                                : "connected_server_differs_from_expected_product");
                        if (!matches) exit = 3;
                    } finally {
                        connection.rollback();
                    }
                }
            }
        } catch (Exception failure) {
            report.put("status", "preflight_failed");
            report.put("error_type", failure.getClass().getSimpleName());
            if (failure instanceof SQLException sql) {
                report.put("sql_state", sql.getSQLState()); report.put("vendor_error_code", sql.getErrorCode());
            }
            String detail = Objects.toString(failure.getMessage(), "");
            for (String secret : List.of(password, username, url)) {
                if (!secret.isEmpty()) detail = detail.replace(secret, "<redacted>");
            }
            report.put("error", detail.substring(0, Math.min(500, detail.length())));
            exit = 2;
        }
        Path output = Path.of(args[0]);
        Files.writeString(output, JSON.writerWithDefaultPrettyPrinter().writeValueAsString(report));
        System.out.println(JSON.writeValueAsString(Map.of("status", report.get("status"),
                "connected", report.get("connected"), "database_writes_performed", false,
                "primary_standby_switch_performed", false)));
        if (exit != 0) System.exit(exit);
    }
}
