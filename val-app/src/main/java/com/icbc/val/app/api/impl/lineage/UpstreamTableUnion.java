package com.icbc.val.app.api.impl.lineage;

import com.icbc.val.api.lineage.dto.AssetUpstreamTablesDTO;
import com.icbc.val.domain.model.lineage.graph.ScopedReference;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;

final class UpstreamTableUnion {
    private final ArrayDeque<Visit> pending = new ArrayDeque<>();
    private final Map<String, String> firstRoot = new HashMap<>();
    private final Set<String> reachedFromMultipleRoots = new HashSet<>();
    private final Set<String> upstream = new HashSet<>();

    private record Visit(String id, String root) {}

    AssetUpstreamTablesDTO collect(Collection<String> roots, int maxTables,
            Function<List<String>, Map<String, Collection<String>>> loadUpstream) {
        for (String root : roots) {
            enqueue(root, root);
        }
        while (!pending.isEmpty()) {
            var batch = new ArrayList<Visit>();
            while (!pending.isEmpty() && batch.size() < 200) {
                batch.add(pending.removeFirst());
            }
            var neighbors = loadUpstream.apply(batch.stream().map(Visit::id).distinct().toList());
            for (var visit : batch) {
                if (!expand(visit, neighbors.get(visit.id()), maxTables)) {
                    return result(roots.size(), true);
                }
            }
        }
        return result(roots.size(), false);
    }

    private boolean expand(Visit visit, Collection<String> sources, int maxTables) {
        for (String source : sources) {
            if (!source.equals(visit.root()) && !upstream.contains(source)) {
                if (upstream.size() == maxTables) {
                    return false;
                }
                upstream.add(source);
            }
            enqueue(source, visit.root());
        }
        return true;
    }

    private void enqueue(String id, String root) {
        String previous = firstRoot.putIfAbsent(id, root);
        if (previous == null || (!previous.equals(root) && reachedFromMultipleRoots.add(id))) {
            pending.addLast(new Visit(id, root));
        }
    }

    private AssetUpstreamTablesDTO result(int rootCount, boolean truncated) {
        var names = upstream.stream().map(id -> ScopedReference.plain(id.substring("table:".length())))
                .distinct().sorted().toList();
        return new AssetUpstreamTablesDTO(rootCount, names, truncated);
    }
}
