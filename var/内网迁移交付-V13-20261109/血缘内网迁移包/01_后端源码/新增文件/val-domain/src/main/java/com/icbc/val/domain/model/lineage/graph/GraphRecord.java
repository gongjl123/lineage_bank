package com.icbc.val.domain.model.lineage.graph;

import java.util.AbstractMap;
import java.util.AbstractSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Objects;
import java.util.Set;
import java.util.function.BiConsumer;

/** 固定布局的不可变图记录；所有记录共享字段键及其位置索引，减少重复对象。 */
final class GraphRecord extends AbstractMap<String, Object> {
    private static final String[] DEFINITION = {
        "id",
        "document",
        "index",
        "target",
        "script_name",
        "sources",
        "transform_logic",
        "metadata",
        "business_line"
    };
    private static final String[] RELATION = {
        "id",
        "source",
        "target",
        "document",
        "derivation_id",
        "derivation_index",
        "source_index",
        "path",
        "logic_path",
        "logic_inherited",
        "logic",
        "metadata",
        "script_name",
        "business_line"
    };
    private static final Layout RAW_DEFINITION = new Layout(DEFINITION);
    private static final Layout MAPPED_DEFINITION =
            new Layout(join(DEFINITION, "original_target", "original_sources", "mapping_applied"));
    private static final Layout RAW_RELATION = new Layout(join(RELATION, "sql_analysis"));
    private static final Layout RAW_CORRECTED_RELATION =
            new Layout(join(RELATION, "sql_analysis", "value_lineage_correction"));
    private static final Layout MAPPED_RELATION =
            new Layout(
                    join(
                            RELATION,
                            "original_source",
                            "original_target",
                            "mapping_applied",
                            "sql_analysis"));
    private static final Layout MAPPED_CORRECTED_RELATION =
            new Layout(
                    join(
                            RELATION,
                            "original_source",
                            "original_target",
                            "mapping_applied",
                            "sql_analysis",
                            "value_lineage_correction"));

    private final Layout layout;
    private final Object[] recordValues;

    private GraphRecord(Layout layout, Map<String, Object> source) {
        if (source.size() != layout.keys.length) {
            throw new IllegalArgumentException("Unexpected graph record fields");
        }
        this.layout = layout;
        this.recordValues = new Object[layout.keys.length];
        source.forEach(
                (key, value) -> {
                    Integer index = layout.positions.get(key);
                    if (index == null) {
                        throw new IllegalArgumentException("Unexpected graph record field: " + key);
                    }
                    recordValues[index] = value;
                });
    }

    static Map<String, Object> definition(Map<String, Object> source, boolean mapped) {
        return new GraphRecord(mapped ? MAPPED_DEFINITION : RAW_DEFINITION, source);
    }

    static Map<String, Object> relation(Map<String, Object> source, boolean mapped) {
        boolean corrected = source.containsKey("value_lineage_correction");
        Layout selected;
        if (mapped) {
            selected = corrected ? MAPPED_CORRECTED_RELATION : MAPPED_RELATION;
        } else {
            selected = corrected ? RAW_CORRECTED_RELATION : RAW_RELATION;
        }
        return new GraphRecord(selected, source);
    }

    @Override
    public int size() {
        return recordValues.length;
    }

    @Override
    public boolean containsKey(Object key) {
        return key != null && layout.positions.containsKey(key);
    }

    @Override
    public Object get(Object key) {
        Integer index = key == null ? null : layout.positions.get(key);
        return index == null ? null : recordValues[index];
    }

    @Override
    public void forEach(BiConsumer<? super String, ? super Object> action) {
        Objects.requireNonNull(action);
        for (int i = 0; i < recordValues.length; i++) {
            action.accept(layout.keys[i], recordValues[i]);
        }
    }

    @Override
    public Object put(String key, Object value) {
        throw new UnsupportedOperationException();
    }

    @Override
    public Object remove(Object key) {
        throw new UnsupportedOperationException();
    }

    @Override
    public void putAll(Map<? extends String, ?> recordValues) {
        throw new UnsupportedOperationException();
    }

    @Override
    public void clear() {
        throw new UnsupportedOperationException();
    }

    @Override
    public Set<Entry<String, Object>> entrySet() {
        return new AbstractSet<>() {
            @Override
            public int size() {
                return recordValues.length;
            }

            @Override
            public boolean contains(Object value) {
                return value instanceof Entry<?, ?> entry
                        && containsKey(entry.getKey())
                        && Objects.equals(get(entry.getKey()), entry.getValue());
            }

            @Override
            public Iterator<Entry<String, Object>> iterator() {
                return new Iterator<>() {
                    private int next;

                    @Override
                    public boolean hasNext() {
                        return next < recordValues.length;
                    }

                    @Override
                    public Entry<String, Object> next() {
                        if (!hasNext()) {
                            throw new NoSuchElementException();
                        }
                        int index = next++;
                        return new SimpleImmutableEntry<>(layout.keys[index], recordValues[index]);
                    }
                };
            }
        };
    }

    private static String[] join(String[] prefix, String... suffix) {
        String[] result = java.util.Arrays.copyOf(prefix, prefix.length + suffix.length);
        System.arraycopy(suffix, 0, result, prefix.length, suffix.length);
        return result;
    }

    private static final class Layout {
        private final String[] keys;
        private final Map<String, Integer> positions;

        private Layout(String[] keys) {
            this.keys = keys;
            Map<String, Integer> indexes = new LinkedHashMap<>();
            for (int i = 0; i < keys.length; i++) {
                indexes.put(keys[i], i);
            }
            this.positions = Map.copyOf(indexes);
        }
    }
}
