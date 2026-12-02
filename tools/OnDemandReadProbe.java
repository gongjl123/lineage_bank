import com.fasterxml.jackson.databind.ObjectMapper;
import com.icbc.val.domain.model.lineage.graph.LineageReadGraph;
import com.icbc.val.domain.model.lineage.query.LineageNeighborQueryDO;
import com.icbc.val.domain.model.lineage.query.LineageNodeSearchDO;
import com.icbc.val.domain.model.lineage.query.LineageNameMatchDO;
import com.icbc.val.infrastructure.lineage.local.LineageLocalMyBatis;
import com.icbc.val.infrastructure.lineage.repository.impl.LineageReadRepositoryImpl;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import java.util.*;

/** SELECT-only probe; credentials arrive through stdin and are never printed. No schema initialization. */
public final class OnDemandReadProbe {
    public static void main(String[] args) throws Exception {
        var json = new ObjectMapper();
        var config = json.readTree(System.in);
        var source = new DriverManagerDataSource(config.path("jdbc_url").asText(),
                config.path("username").asText(), config.path("password").asText());
        source.setDriverClassName("org.postgresql.Driver");
        var transactions = new DataSourceTransactionManager(source);
        transactions.setEnforceReadOnly(true);
        var sessions=LineageLocalMyBatis.sessions(source);
        var reads = new LineageReadRepositoryImpl(source, sessions, transactions,
                "gaussdb", config.path("schema").asText(), "lineage_", new com.icbc.val.infrastructure.lineage.repository.LineageReadLimitsDO(10000, 16 * 1024 * 1024, 30));
        var report = new LinkedHashMap<String, Object>();
        try {
            reads.read(null, session -> {
                report.put("revision", session.revision().revision());
                String namespace="\""+config.path("schema").asText()+"\".\"lineage_";
                var metadata=sessions.getMapper(com.icbc.val.infrastructure.mapper.LineageDocumentReadMapper.class);
                long documents=metadata.allCount(namespace+"documents\"");
                if(documents>10000)throw new IllegalArgumentException("Read-only publication metadata probe is capped at 10000 documents");
                var total=new com.icbc.val.domain.model.lineage.LineagePublicationSizeDO(0,0,0,0);
                for(var row:metadata.publicationSizes(namespace+"documents\"",namespace+"payloads\"",false,10001))
                    total=total.plus(new com.icbc.val.domain.model.lineage.LineagePublicationSizeDO(1,row.bytes(),row.derivations(),row.relations()));
                report.put("publication_input",total);
                try{com.icbc.val.domain.model.lineage.LineagePublicationLimitsDO.defaults().require(total);report.put("default_input_budget_allows_data",true);}
                catch(com.icbc.val.domain.model.lineage.exception.LineagePublicationLimitException exceeded){report.put("default_input_budget_allows_data",false);}
                report.put("publication_input_scope","encoded input and record counts only; not heap or container capacity");
                for (String kind : List.of("table", "column", "constant")) {
                    var page = session.search(new LineageNodeSearchDO("", kind, "", "", "all", "", "", "", "", "", List.of(), 0, 1));
                    report.put(kind + "_total", page.total());
                    if (page.items().isEmpty()) continue;
                    String id = page.items().get(0).id();
                    var neighbors = session.neighbors(new LineageNeighborQueryDO(List.of(id), kind.equals("table") ? "table" : "column",
                            "both", true, true, 0, 10, !kind.equals("table")));
                    report.put(kind + "_neighbors", neighbors.total());
                    if (kind.equals("table")) {
                        report.put("related_fields", session.relatedFieldCount(id));
                        var graph = new LineageReadGraph(session, false).subgraph(id, "both", 0, 1, false, 1, null);
                        report.put("bounded_graph_nodes", ((List<?>) graph.get("nodes")).size());
                    }
                }
                var filtered = session.search(new LineageNodeSearchDO("escaped_%!", "column", "missing", "missing", "defined", "table:missing",
                        "east", "missing", "missing", "", List.of(new LineageNameMatchDO("APP", "S", "T", "ID")), 0, 1));
                report.put("filtered_query_total", filtered.total());
                return null;
            });
            report.put("status", "passed");
        } catch (Exception failure) {
            report.put("status", "failed");
            report.put("failure_type", failure.getClass().getName());
            Throwable cause = failure;
            while (cause.getCause() != null) cause = cause.getCause();
            if (cause instanceof java.sql.SQLException sql) {
                report.put("sql_state", sql.getSQLState());
                if (sql.getSQLState() != null && sql.getSQLState().startsWith("42")) report.put("sql_diagnostic", sql.getMessage());
                // Driver diagnostics may contain connection details; keep them out of the report.
            }
        }
        report.put("database_writes", false);
        System.out.println(json.writeValueAsString(report));
        if (!report.get("status").equals("passed")) System.exit(1);
    }
}
