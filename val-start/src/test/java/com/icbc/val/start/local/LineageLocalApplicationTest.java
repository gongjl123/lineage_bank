package com.icbc.val.start.local;

import com.icbc.val.domain.model.lineage.repository.LineageRepository;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import static org.junit.Assert.*;

/** The seven-module application must still boot and release its local resources. */
public class LineageLocalApplicationTest {
    @Rule public TemporaryFolder temporary = new TemporaryFolder();

    @Test
    public void testStandaloneBootstrapLoadsRelocatedConfigurationAndCloses() throws Exception {
        try (var database = new GaussTestDatabase()) {
            LineageLocalApplication.main(
                    new String[] {
                        "--spring.main.web-application-type=none",
                        "--lineage.bootstrap-only=true",
                        "--spring.config.import=optional:classpath:/no-local-test-import.yml",
                        "--lineage.query.mode=snapshot",
                        "--lineage.database.backend=gaussdb",
                        "--lineage.database.url=" + database.url,
                        "--lineage.database.username=" + database.username,
                        "--lineage.database.password=" + database.password,
                        "--lineage.database.managed-data-source=false",
                        "--lineage.database.initialize-schema=true",
                        "--lineage.database.schema=" + database.schema,
                        "--lineage.database.table-prefix=lineage_",
                        "--lineage.catalog.dqc-enabled=false",
                        "--lineage.catalog.mapping-file=",
                        "--lineage.catalog.name-dictionary-file="
                    });
            try (var connection =
                            java.sql.DriverManager.getConnection(
                                    database.url, database.username, database.password);
                    var statement = connection.createStatement();
                    var rows =
                            statement.executeQuery("SELECT version FROM lineage_schema_version")) {
                assertTrue(rows.next());
                assertEquals(LineageRepository.SCHEMA_VERSION, rows.getInt(1));
                assertFalse(rows.next());
            }
        }
    }
}
