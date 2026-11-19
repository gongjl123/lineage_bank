package com.icbc.val.start.local;

import com.icbc.val.domain.model.lineage.util.LineageDigestUtils;
import com.icbc.val.domain.model.lineage.catalog.NameDictionary;
import com.icbc.val.domain.model.lineage.catalog.TableNameMapper;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.apache.poi.ss.usermodel.DataFormatter;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.ss.usermodel.Workbook;
import org.apache.poi.ss.usermodel.WorkbookFactory;
import org.springframework.core.io.Resource;
import org.springframework.core.io.ClassPathResource;
import org.springframework.core.io.FileSystemResource;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/** 仅在数据库首次初始化时加载 V6 映射工作簿和名称字典，供本地运行使用。 */
public final class LineageCatalogSeedLoader {

    private static final List<String> MAPPING_SHEETS = List.of("EAST湖表映射", "一表通湖表映射");
    private static final TypeReference<List<Map<String, Object>>> ROWS = new TypeReference<>() { };

    private final ObjectMapper json;

    public LineageCatalogSeedLoader(ObjectMapper json) {
        this.json = json;
    }

    public TableNameMapper tableMappings(String configuredPath) {
        if (configuredPath == null || configuredPath.isBlank()) {
            return TableNameMapper.empty();
        }
        Resource resource = requiredResource(configuredPath, "Table mapping workbook");
        Map<String, String> mappings = new LinkedHashMap<>();
        Map<String, Set<String>> sheets = new LinkedHashMap<>();
        DataFormatter formatter = new DataFormatter(Locale.ROOT);
        try (InputStream input = resource.getInputStream(); Workbook workbook = WorkbookFactory.create(input)) {
            for (String sheetName : MAPPING_SHEETS) {
                Sheet sheet = workbook.getSheet(sheetName);
                if (sheet == null) {
                    throw new IllegalArgumentException("Table mapping workbook is missing sheet: " + sheetName);
                }
                collectMappings(sheet, sheetName, formatter, mappings, sheets);
            }
            try (InputStream fingerprintInput = resource.getInputStream()) {
                return new TableNameMapper(mappings, sheets, resource.getFilename(),
                        LineageDigestUtils.sha256(fingerprintInput.readAllBytes()), "excel", null);
            }
        } catch (IOException exception) {
            throw new IllegalArgumentException("Cannot read table mapping workbook: " + configuredPath, exception);
        }
    }

    private void collectMappings(Sheet sheet, String sheetName, DataFormatter formatter,
            Map<String, String> mappings, Map<String, Set<String>> sheets) {
        for (int index = 1; index <= sheet.getLastRowNum(); index++) {
            Row row = sheet.getRow(index);
            String source = cell(formatter, row, 0);
            String target = cell(formatter, row, 1);
            if (source.isEmpty() && target.isEmpty()) {
                continue;
            }
            if (!validTable(source) || !validTable(target)) {
                throw new IllegalArgumentException("Invalid table mapping at " + sheetName + " row " + (index + 1));
            }
            String previous = mappings.putIfAbsent(source, target);
            if (previous != null && !previous.equals(target)) {
                throw new IllegalArgumentException("Conflicting table mapping for " + source);
            }
            sheets.computeIfAbsent(source, key -> new LinkedHashSet<>()).add(sheetName);
        }
    }

    public NameDictionary nameDictionary(String configuredPath) {
        if (configuredPath == null || configuredPath.isBlank()) {
            return NameDictionary.empty();
        }
        Resource resource = requiredResource(configuredPath, "Name dictionary seed");
        try (InputStream input = resource.getInputStream()) {
            JsonNode root = json.readTree(input);
            if (root.path("format_version").asInt() != 2 || !root.path("entries").isArray()
                    || !root.path("sources").isArray()) {
                throw new IllegalArgumentException("Name dictionary seed format must be version 2");
            }
            List<Map<String, Object>> entries = json.convertValue(root.path("entries"), ROWS);
            List<Map<String, Object>> sources = json.convertValue(root.path("sources"), ROWS);
            return new NameDictionary(entries, sources, "seed", null);
        } catch (IOException exception) {
            throw new IllegalArgumentException("Cannot read name dictionary seed: " + configuredPath, exception);
        }
    }

    private Resource requiredResource(String value, String label) {
        Resource resource = value.startsWith("classpath:") ? new ClassPathResource(value.substring(10))
                : new FileSystemResource(Path.of(value).toAbsolutePath().normalize());
        if (!resource.exists() || !resource.isReadable()) {
            throw new IllegalArgumentException(label + " does not exist: " + value);
        }
        return resource;
    }

    private String cell(DataFormatter formatter, Row row, int index) {
        return row == null ? "" : formatter.formatCellValue(row.getCell(index)).trim().toUpperCase(Locale.ROOT);
    }

    private boolean validTable(String value) {
        return value.indexOf('.') > 0 && !value.endsWith(".") && !value.contains("::");
    }
}
