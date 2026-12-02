package com.icbc.val.infrastructure.lineage.repository.impl;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.icbc.val.domain.model.lineage.graph.LineageGraph;
import com.icbc.val.domain.model.lineage.graph.MappedLineageGraph;
import com.icbc.val.infrastructure.lineage.local.LineageLocalStorage;
import com.icbc.val.infrastructure.lineage.sql.DruidValueLineageDecider;
import java.nio.file.*;
import java.util.List;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

/** Prepare a valid empty projection in a private local seed, before any measured imports. */
public final class ActualInputEmptyProjection {
    public static void main(String[] args) throws Exception {
        Path fixture=Path.of(args[0]).toAbsolutePath().normalize();
        if(!fixture.getFileName().toString().equals("fixture")
                ||!fixture.getParent().getFileName().toString().equals("actual-input-validation-20261106"))
            throw new IllegalArgumentException("Private fixture only");
        var json=new ObjectMapper().findAndRegisterModules();
        var manifest=json.readTree(Files.readString(fixture.resolve("fixture.json")));
        if(manifest.path("initialDocuments").asInt(-1)!=0||manifest.path("documents").size()!=1500
                ||manifest.path("emptyProjectionPrepared").asBoolean())throw new AssertionError("Wrong fixture state");
        var source=new DriverManagerDataSource("jdbc:sqlite:"+fixture.resolve("source.sqlite3"));
        source.setDriverClassName("org.sqlite.JDBC");
        try(var repository=LineageLocalStorage.open(source,"sqlite","",json,false,"lineage_",false)) {
            var state=repository.loadState(false);
            var raw=new LineageGraph(List.of(),List.of(),new DruidValueLineageDecider());
            var graph=new MappedLineageGraph(raw,state.catalog().mapper(),state.catalog().dictionary(),state.catalog().metadata());
            if (!repository.loadDocuments().isEmpty()) throw new AssertionError("Nonempty seed");
            var lease = repository.acquireWrite(java.util.UUID.randomUUID().toString(), 120000);
            try { repository.publishQueryProjection(graph, lease, state.revision()); }
            finally { repository.releaseWrite(lease); }
        }
        ((com.fasterxml.jackson.databind.node.ObjectNode)manifest).put("emptyProjectionPrepared",true);
        Files.writeString(fixture.resolve("fixture.json"),json.writerWithDefaultPrettyPrinter().writeValueAsString(manifest));
        System.out.println("Empty query projection prepared using production graph and writer classes.");
    }
}
