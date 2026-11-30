package com.icbc.val.start.local;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.icbc.val.api.lineage.LineageImportJobService;
import com.icbc.val.domain.model.lineage.ImportFile;
import com.icbc.val.domain.model.lineage.enums.BusinessLine;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import com.icbc.val.domain.model.lineage.LineageSharedRecordLimitsDO;
import com.icbc.val.infrastructure.lineage.local.LineageLocalStorage;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import javax.sql.DataSource;
import org.junit.Test;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.web.servlet.context.ServletWebServerApplicationContext;
import static org.junit.Assert.*;

public class LineageImportHistoryGaussTest {
    @Test
    public void testBulkReassignmentUpdatesAllSharedHistoryRows() throws Exception {
        try (var database = new GaussTestDatabase()) {
            var source = new DriverManagerDataSource(database.url, database.username, database.password);
            var jdbc = new JdbcTemplate(source);
            try (var repository = LineageLocalStorage.open(source, "gaussdb", database.schema, new ObjectMapper(), true, "lineage_", false)) {
                jdbc.update("INSERT INTO lineage_payloads(key,data) VALUES ('sample',?)", new byte[]{1});
                jdbc.update("INSERT INTO lineage_documents(id,filename,hash,line,application,import_schema,original_key,normalized_key,issues)"
                        + " SELECT 'doc_'||seq,seq||'.json',md5(seq::text),'source',CASE WHEN seq<=20 THEN 'FSIS' ELSE 'OTHER' END,"
                        + " 'S','sample','sample','[]' FROM generate_series(1,1292) seq");
                jdbc.update("INSERT INTO lineage_import_file(batch,item,name,size,digest,doc)"
                        + " SELECT 'batch',row_number() OVER (ORDER BY id),filename,1,hash,id FROM lineage_documents");
                jdbc.update("INSERT INTO lineage_import_file(batch,item,name,size,digest,doc)"
                        + " SELECT 'shared',item,name,size,digest,doc FROM lineage_import_file WHERE name='21.json'");
                var selection = jdbc.queryForList("SELECT id AS dataset_id FROM lineage_documents");
                var limits = new LineageSharedRecordLimitsDO(86400000, 0, 0);
                var job = repository.createSharedRecord("jobs", "move", Map.of("operation", "reassign"), true, 0, limits);
                repository.createSharedRecord("job-inputs", "move", Map.of("documents", selection, "actor", "test-user",
                        "line", "destination", "application", "FSIS", "schema", ""), false, 0, limits);
                assertEquals(1292, jdbc.queryForList("SELECT source FROM lineage_import_move WHERE target_application='FSIS' AND target_schema='S'").size());
                jdbc.update("UPDATE lineage_documents SET id='new_'||id,application='FSIS' WHERE application='OTHER'");
                repository.updateSharedRecord(job, Map.of("operation", "reassign", "status", "succeeded"), false, 0, 86400000);
                assertEquals(1272, jdbc.queryForList("SELECT doc FROM lineage_import_file WHERE batch='batch' AND corrected_by='test-user'").size());
                assertEquals("new_doc_21", jdbc.queryForObject("SELECT doc FROM lineage_import_file WHERE batch='shared'", String.class));
                assertTrue(jdbc.queryForList("SELECT job FROM lineage_import_move").isEmpty());
            }
        }
    }

    @Test
    public void testJavaImportAndHttpArchiveOnIsolatedSchema() throws Exception {
        try (var database = new GaussTestDatabase(); var context = SpringApplication.run(LineageLocalApplication.class,
                "--server.address=127.0.0.1", "--server.port=0", "--spring.config.import=optional:classpath:/no-local-test-import.yml",
                "--lineage.query.mode=snapshot", "--lineage.database.backend=gaussdb", "--lineage.database.url=" + database.url,
                "--lineage.database.username=" + database.username, "--lineage.database.password=" + database.password,
                "--lineage.database.schema=" + database.schema, "--lineage.database.initialize-schema=true",
                "--lineage.database.table-prefix=lineage_", "--lineage.catalog.dqc-enabled=false")) {
            DataSource source = context.getBean("primaryDataSource", DataSource.class);
            try (var connection = source.getConnection(); var statement = connection.createStatement()) {
                statement.execute(Files.readString(Path.of("../deploy/lineage-import-history-gauss.sql")));
            }
            String content = Files.readString(Path.of("../tools/import-trial/客户主表.json"));
            String batch = context.getBean(LineageImportJobService.class).submit(List.of(new ImportFile(BusinessLine.EAST, "sample.json", content)), false);
            var mapper = context.getBean(ObjectMapper.class);
            int port = ((ServletWebServerApplicationContext) context).getWebServer().getPort();
            String url = "http://127.0.0.1:" + port + "/lineage-service/import-history";
            var client = HttpClient.newHttpClient();
            var request = HttpRequest.newBuilder(URI.create(url)).GET().build();
            long deadline = System.nanoTime() + java.util.concurrent.TimeUnit.SECONDS.toNanos(30);
            String status;
            do {
                var response = client.send(request, HttpResponse.BodyHandlers.ofByteArray());
                assertEquals(200, response.statusCode());
                var row = mapper.readTree(response.body()).at("/result/rows/0");
                assertEquals(batch, row.path("id").asText());
                assertEquals("未记录", row.path("actor").asText());
                status = row.path("status").asText();
                if ("processing".equals(status)) {
                    Thread.sleep(20);
                }
            } while ("processing".equals(status) && System.nanoTime() < deadline);
            assertEquals("succeeded", status);
            var file = client.send(HttpRequest.newBuilder(URI.create(url + "/" + batch + "/file/0")).GET().build(), HttpResponse.BodyHandlers.ofByteArray());
            assertEquals(200, file.statusCode());
            assertArrayEquals(content.getBytes(StandardCharsets.UTF_8), file.body());
        }
    }
}
