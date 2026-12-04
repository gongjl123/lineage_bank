package com.icbc.val.web.controller.lineage;

import com.icbc.val.domain.model.audit.AuditEventType;
import com.icbc.val.web.audit.annotation.OperationAudit;
import jakarta.servlet.http.HttpServletResponse;
import org.junit.Test;
import org.springframework.core.annotation.AnnotatedElementUtils;
import org.springframework.web.bind.annotation.RequestMapping;
import java.util.HashSet;
import java.util.Set;
import static org.junit.Assert.*;

/** Guards audit scope and prevents query payloads from being used as audit targets. */
public class LineageQueryAuditTest {
    private static final Set<Class<?>> CONTROLLERS = Set.of(
            LineageController.class, AssetLineageController.class,
            LineageCatalogController.class, LineageImportHistoryController.class);

    @Test
    public void testBatchFiltersKeepFixedAuditIdentity() throws NoSuchMethodException {
        // given 导入历史列表接收分页和五个可选条件参数
        var method = LineageImportHistoryController.class.getDeclaredMethod("batches", int.class, int.class,
                Long.class, Long.class, String.class, String.class, String.class);
        // when 读取筛选查询的审计元数据
        var audit = method.getAnnotation(OperationAudit.class);
        // then 以固定列表标识记录查询，应用和时间不进入审计对象
        assertEquals(AuditEventType.QUERY, audit.eventType());
        assertEquals("LINEAGE_IMPORT_HISTORY_BATCH_QUERY", audit.functionCode());
        assertEquals("lineage-import-history", audit.targetId());
        assertEquals("导入批次列表", audit.targetName());
    }

    @Test
    public void testPostedSearchAuditsOnlyFixedListIdentity() throws NoSuchMethodException {
        // given 列表按请求体筛选导入人和时间
        var method = LineageImportHistoryController.class.getDeclaredMethod("searchBatches",
                com.icbc.val.api.lineage.param.LineageImportHistoryQueryParam.class);
        // when 读取条件查询的操作审计
        var audit = method.getAnnotation(OperationAudit.class);
        // then 审计使用独立查询编码和固定对象标识
        assertEquals("LINEAGE_IMPORT_HISTORY_BATCH_SEARCH", audit.functionCode());
        assertEquals(AuditEventType.QUERY, audit.eventType());
        assertEquals("lineage-import-history", audit.targetId());
        assertEquals("导入批次列表", audit.targetName());
    }

    @Test
    public void testEndpointsKeepPollingAndPageBootstrapUnaudited() {
        Set<String> quiet =
                Set.of(
                        "LineageController.lines",
                        "LineageController.stats",
                        "LineageController.importLimits",
                        "LineageController.importJobStatus",
                        "LineageController.uploadStatus",
                        "LineageCatalogController.metadata",
                        "LineageCatalogController.applications");
        Set<String> remaining = new HashSet<>(quiet);
        Set<String> codes = new HashSet<>();
        for (Class<?> type : CONTROLLERS) {
            for (var method : type.getDeclaredMethods()) {
                if (!AnnotatedElementUtils.hasAnnotation(method, RequestMapping.class)) {
                    continue;
                }
                String name = type.getSimpleName() + "." + method.getName();
                var audit = method.getAnnotation(OperationAudit.class);
                if (quiet.contains(name)) {
                    assertNull("Polling/bootstrap must not create operation audit: " + name, audit);
                    remaining.remove(name);
                } else {
                    assertNotNull("User operations must have an audit policy: " + name, audit);
                    assertTrue(
                            "Function codes must be unique: " + name,
                            codes.add(audit.functionCode()));
                }
            }
        }
        assertTrue("Exemptions must point to real endpoints", remaining.isEmpty());
    }

    @Test
    public void testOriginalDownloadsIdentifyBatchAndSingleFileWithoutRecordingContents() throws NoSuchMethodException {
        var controller = LineageImportHistoryController.class;
        var single = controller.getDeclaredMethod("file", String.class, int.class, HttpServletResponse.class);
        var zip = controller.getDeclaredMethod("zip", String.class, String.class, String.class, HttpServletResponse.class);
        for (var method : Set.of(single, zip)) {
            var audit = method.getAnnotation(OperationAudit.class);
            assertNotNull(audit);
            assertEquals(AuditEventType.DOWNLOAD, audit.eventType());
            assertEquals("血缘管理", audit.menuName());
            assertEquals("LINEAGE", audit.targetType());
            assertEquals("#" + method.getParameters()[0].getName(), audit.targetId());
            assertEquals("#batch", audit.targetId());
            assertEquals("", audit.targetKey());
        }
        var singleAudit = single.getAnnotation(OperationAudit.class);
        assertEquals("#" + single.getParameters()[1].getName(), singleAudit.targetName());
        assertEquals("#item", singleAudit.targetName());
        assertEquals("导入批次", zip.getAnnotation(OperationAudit.class).targetName());
    }

    @Test
    public void testQueriesRecordOnlyScalarIdentityAndNeverSearchOrResponsePayloads() {
        Set<String> existingPreviews = Set.of("previewReassignment", "previewMetadata", "preview");
        Set<String> allowed =
                Set.of(
                        "#id",
                        "#batch",
                        "#nodeId",
                        "#table",
                        "#param.id",
                        "#param.nodeId",
                        "#param.tableEnName");
        int queries = 0;
        for (Class<?> type : CONTROLLERS) {
            for (var method : type.getDeclaredMethods()) {
                var audit = method.getAnnotation(OperationAudit.class);
                if (audit == null
                        || audit.eventType() != AuditEventType.QUERY
                        || existingPreviews.contains(method.getName())) {
                    continue;
                }
                queries++;
                assertEquals(
                        "Do not feed entire requests into a custom resolver",
                        "",
                        audit.targetKey());
                for (String expression : new String[] {audit.targetId(), audit.targetName()}) {
                    assertFalse(
                            "Do not serialize the returned graph or SQL",
                            expression.startsWith("#result"));
                    if (expression.startsWith("#")) {
                        assertTrue(
                                "Only scalar identity fields belong in audit: " + expression,
                                allowed.contains(expression));
                        String[] parts = expression.substring(1).split("\\.");
                        var parameter =
                                java.util.Arrays.stream(method.getParameters())
                                        .filter(p -> p.getName().equals(parts[0]))
                                        .findFirst()
                                        .orElseThrow();
                        if (parts.length == 1) {
                            assertEquals(String.class, parameter.getType());
                        } else {
                            String getter =
                                    "get"
                                            + Character.toUpperCase(parts[1].charAt(0))
                                            + parts[1].substring(1);
                            try {
                                assertEquals(
                                        String.class,
                                        parameter.getType().getMethod(getter).getReturnType());
                            } catch (NoSuchMethodException failure) {
                                throw new AssertionError(failure);
                            }
                        }
                    }
                }
            }
        }
        assertEquals(
                "Asset/detail/list queries and current configuration are covered", 29, queries);
    }
}
