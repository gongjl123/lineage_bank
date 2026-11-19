package com.icbc.val.app.api.impl.lineage;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.icbc.val.domain.model.lineage.*;
import com.icbc.val.domain.model.lineage.exception.LineagePublicationLimitException;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.LongSupplier;

/** 只在一次发布期间生效；写入作用域结束后，由服务清除相关引用。 */
final class LineagePublicationBudget {
    private final LineagePublicationLimitsDO limits;
    private final LongSupplier clock;
    private final long started;
    private final ObjectMapper json = new ObjectMapper().findAndRegisterModules();
    private final Map<String, LineageStoredDocumentDO> original = new LinkedHashMap<>();
    private Map<String, LineagePublicationSizeDO> sizes = Map.of();
    private final Map<LineageStoredDocumentDO, LineagePublicationSizeDO> measured =
            new IdentityHashMap<>();
    private long inputBytes, inputDocuments;
    private final Map<Boolean, Map<String, Object>> statistics = new java.util.HashMap<>();

    LineagePublicationBudget(LineagePublicationLimitsDO limits, LongSupplier clock) {
        this.limits = limits;
        this.clock = clock;
        this.started = clock.getAsLong();
    }

    void loaded(LineagePublicationInputDO input) {
        checkpoint();
        sizes = input.documentSizes();
        for (var item : input.state().documents()) {
            original.put(item.id(), item);
        }
    }

    Map<String, LineageStoredDocumentDO> workingCopy(Map<String, LineageStoredDocumentDO> source) {
        return new LinkedHashMap<>(source);
    }

    void input(String text) {
        checkpoint();
        inputBytes =
                Math.addExact(
                        inputBytes, text.getBytes(java.nio.charset.StandardCharsets.UTF_8).length);
        limits.require(new LineagePublicationSizeDO(++inputDocuments, inputBytes, 0, 0));
    }

    void candidate(Map<String, LineageStoredDocumentDO> documents) {
        checkpoint();
        var total = new LineagePublicationSizeDO(0, 0, 0, 0);
        for (var item : documents.values()) {
            var size =
                    original.get(item.id()) == item
                            ? sizes.get(item.id())
                            : measured.computeIfAbsent(item, this::measure);
            total = total.plus(size);
            limits.require(total);
            checkpoint();
        }
    }

    private LineagePublicationSizeDO measure(LineageStoredDocumentDO item) {
        long definitions = item.normalized().derivations().size();
        long relations =
                item.normalized().derivations().stream()
                        .mapToLong(row -> row.sources().size())
                        .sum();
        limits.require(new LineagePublicationSizeDO(1, 0, definitions, relations));
        try {
            long bytes =
                    (long) item.originalJsonBytes().length
                            + json.writeValueAsBytes(item.normalized()).length
                            + json.writeValueAsBytes(item.issues()).length
                            + 4L
                                    * (item.id().length()
                                            + item.line().length()
                                            + item.filename().length()
                                            + item.hash().length())
                            + 128;
            return new LineagePublicationSizeDO(1, bytes, definitions, relations);
        } catch (java.io.IOException failure) {
            throw new IllegalArgumentException("无法核对发布输入大小", failure);
        }
    }

    void checkpoint() {
        long elapsed = clock.getAsLong() - started;
        if (elapsed < 0
                || elapsed
                        >= java.util.concurrent.TimeUnit.SECONDS.toNanos(
                                limits.maxCalculationSeconds())) {
            throw new LineagePublicationLimitException("本次发布计算超过时限，已停止发布，请缩小批次或检查数据规模");
        }
    }

    Map<String, Object> statistics(
            boolean raw, java.util.function.Supplier<Map<String, Object>> load) {
        return statistics.computeIfAbsent(raw, ignored -> load.get());
    }
}
