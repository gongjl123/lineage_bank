import com.icbc.val.domain.model.lineage.enums.BusinessLine;
import com.icbc.val.domain.model.lineage.NormalizedDocument;
import com.icbc.val.common.exception.LineageDataValidationException;
import com.icbc.val.infrastructure.lineage.converter.LineageDocumentConverter;
import com.icbc.val.infrastructure.lineage.parser.LineageJsonParser;
import com.icbc.val.infrastructure.lineage.validator.LineageSchemaValidator;
import com.icbc.val.infrastructure.lineage.validator.LineageSemanticValidator;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.Map;

/** Stream original JSON documents through the same adapter using either accepted package. */
public class SchemaCompatibilityProbe {
    public static void main(String[] args) throws Exception {
        ObjectMapper mapper = new ObjectMapper();
        mapper.enable(SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS);
        LineageDocumentConverter adapter = new LineageDocumentConverter(new LineageJsonParser(),
                new LineageSchemaValidator(), new LineageSemanticValidator());
        try (BufferedReader input = new BufferedReader(new InputStreamReader(System.in, StandardCharsets.UTF_8));
             var output = Files.newBufferedWriter(Path.of(args[0]), StandardCharsets.UTF_8)) {
            String line;
            while ((line = input.readLine()) != null) {
                JsonNode row = mapper.readTree(line);
                String id = row.path("id").asText();
                Object result;
                try {
                    NormalizedDocument document = adapter.parseAndNormalize(row.path("content").asText(),
                            row.path("filename").asText(), BusinessLine.from(row.path("line").asText()));
                    String digest = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                            .digest(mapper.writeValueAsBytes(Map.of("document", document.document(),
                                    "issues", document.issues()))));
                    result = Map.of("id", id, "accepted", true, "normalized_and_issues_sha256", digest);
                } catch (LineageDataValidationException exception) {
                    result = Map.of("id", id, "accepted", false, "errors", exception.getIssues().stream()
                            .map(issue -> Map.of("code", issue.code(), "location", issue.location())).toList());
                }
                output.write(mapper.writeValueAsString(result));
                output.newLine();
            }
        }
    }
}
