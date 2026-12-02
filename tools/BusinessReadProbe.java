import com.fasterxml.jackson.databind.ObjectMapper;
import com.icbc.val.domain.model.lineage.*;
import com.icbc.val.domain.model.lineage.catalog.*;
import com.icbc.val.domain.model.lineage.enums.BusinessLine;
import com.icbc.val.domain.model.lineage.graph.*;
import com.icbc.val.domain.model.lineage.query.*;
import com.icbc.val.infrastructure.lineage.local.*;
import com.icbc.val.infrastructure.lineage.repository.impl.*;
import com.icbc.val.infrastructure.lineage.converter.LineageDocumentConverter;
import com.icbc.val.infrastructure.lineage.parser.LineageJsonParser;
import com.icbc.val.infrastructure.lineage.sql.DruidValueLineageDecider;
import com.icbc.val.infrastructure.lineage.validator.*;
import org.springframework.jdbc.datasource.*;
import java.nio.file.*;
import java.time.Instant;
import java.util.*;

/** Writes only a newly created random rehearsal schema, then drops that exact schema. */
public final class BusinessReadProbe {
    public static void main(String[] args) throws Exception {
        var json=new ObjectMapper().findAndRegisterModules();var config=json.readTree(System.in);
        var source=new DriverManagerDataSource(config.path("jdbc_url").asText(),config.path("username").asText(),config.path("password").asText());
        source.setDriverClassName("org.postgresql.Driver");
        String schema="lineage_biz_"+UUID.randomUUID().toString().replace("-","");boolean owned=false;
        var report=new LinkedHashMap<String,Object>();
        try {
            try(var c=source.getConnection();var s=c.createStatement()){s.execute("CREATE SCHEMA \""+schema+"\"");owned=true;}
            var repository=LineageLocalStorage.open(source,"gaussdb",schema,json,true,"lineage_",false);
            try(var c=source.getConnection();var s=c.createStatement()) {
                s.execute("SET search_path TO \""+schema+"\"");
                for(String name:List.of("映射查询投影V1.sql","查询投影V1升级V2.sql","查询投影V2升级V3.sql"))
                    for(String sql:Files.readString(Path.of("deploy",name)).split(";"))if(!sql.isBlank())s.execute(sql);
            }
            var converter=new LineageDocumentConverter(new LineageJsonParser(),new LineageSchemaValidator(),new LineageSemanticValidator());
            var normalized=converter.parseAndNormalize(Files.readString(Path.of("val-app/src/test/resources/business-scope.json")),"business.json",BusinessLine.EAST);
            var original=normalized.document();var metadata=new LinkedHashMap<>(original.metadata());metadata.put("business_line","east");
            var document=new LineageDocumentDO(original.schemaVersion(),original.datasetId(),original.scriptName(),original.derivations(),metadata);
            var raw=new LineageGraph(List.of(document),List.of(),new DruidValueLineageDecider());
            var mapping=new TableNameMapper(Map.of("S.A","S.B"),Map.of(),"","","database",null);
            var mapped=new MappedLineageGraph(raw,mapping,NameDictionary.empty());
            repository.replaceAll(List.of(new LineageStoredDocumentDO(document.datasetId(),"east","business.json","hash",normalized.original(),document,List.of(),Instant.now())),raw);
            var lease=repository.acquireWrite("business-probe",120000);
            try{repository.publishQueryProjection(mapped,lease,repository.revision());}finally{repository.releaseWrite(lease);}
            var tx=new DataSourceTransactionManager(source);tx.setEnforceReadOnly(true);
            var reader=new LineageReadRepositoryImpl(source,LineageLocalMyBatis.sessions(source),tx,"gaussdb",schema,"lineage_",new com.icbc.val.infrastructure.lineage.repository.LineageReadLimitsDO(10000,16*1024*1024,30));
            for(String view:List.of("raw","mapped")) for(String direction:List.of("upstream","downstream","both"))for(String mode:List.of("proven","legacy")) {
                reader.read(repository.revision(),s->{
                    var context=new LineageBusinessQueryDO(view,"column:S.ORG::X","保函",LineageBusinessQueryDO.Purpose.FIELD,mode,direction);
                    var data=new LineageReadBusinessGraph(s.business(context),context).field(direction,4,20,true,20);
                    Map<String,Object> expected;
                    if(view.equals("raw")) expected=raw.business().fieldLineage("column:S.ORG::X","保函",direction,new com.icbc.val.domain.model.lineage.query.LineageTraversalDO(4,20,true,20),mode);
                    else {
                        expected=mapped.decorateResult(mapped.projectedGraph().business().fieldLineage("column:S.ORG::X","保函",direction,new com.icbc.val.domain.model.lineage.query.LineageTraversalDO(4,20,true,20),mode));
                        data.put("lineage_view","mapped");data.put("scope","explicit_sources_with_table_mapping");data.put("mapping_rule","table_mapping_and_same_name_field");
                    }
                    equal(json,expected,data);return null;
                });
            }
            for(String view:List.of("raw","mapped")) reader.read(repository.revision(),s->{
                var selected=view.equals("raw")?raw:mapped.projectedGraph();
                for(int offset:List.of(0,100)) {
                    var page=s.records(new LineageRecordQueryDO(LineageRecordQueryDO.Kind.BUSINESS_SUMMARY,view,"column:S.ORG::X","","","保","","",offset,1));
                    var expected=selected.business().catalog("保",offset,1,"column:S.ORG::X");
                    equal(json,expected.get("items"),page.items().stream().map(LineageProjectionRecordDO::detail).toList());
                    if(page.total()!=((Number)expected.get("total")).longValue())throw new AssertionError("Business catalog total differs");
                }
                var context=new LineageBusinessQueryDO(view,"column:S.ORG::X","保函",LineageBusinessQueryDO.Purpose.EVIDENCE,"proven");
                var page=s.business(context).records(new LineageRecordQueryDO(LineageRecordQueryDO.Kind.EVIDENCE,view,"column:S.ODS::X","","","p1","","",0,20));
                var allowed=selected.business().evidenceIndexes("保函","column:S.ORG::X","proven");
                var expected=view.equals("raw")?raw.evidence("column:S.ODS::X","","",0,20,"p1",allowed):mapped.evidence("column:S.ODS::X","","",0,20,"p1",allowed);
                equal(json,expected.get("items"),page.items().stream().map(LineageProjectionRecordDO::detail).toList());
                var diagnostics=s.records(new LineageRecordQueryDO(LineageRecordQueryDO.Kind.BUSINESS_DIAGNOSTIC,view,"table:S.ODS","","","","","",0,20));
                equal(json,selected.business().diagnostics("table:S.ODS",0,20).get("status_counts"),diagnostics.statusCounts());
                var search=s.business(new LineageBusinessQueryDO(view,"","保函",LineageBusinessQueryDO.Purpose.SEARCH,"legacy"))
                        .search(new LineageNodeSearchDO("","all","","","all","","","","","",List.of(),0,20));
                if(search.total()!=selected.business().matchingNodeIds("保函").size())throw new AssertionError("Tagged search differs");
                return null;
            });
            report.put("status","passed");report.put("field_graph_cases",12);report.put("catalog_evidence_diagnostics_search","passed");
        } catch(Throwable failure) {
            report.put("status","failed");report.put("failure_type",failure.getClass().getName());
            Throwable cause=failure;while(cause.getCause()!=null)cause=cause.getCause();
            report.put("root_failure_type",cause.getClass().getName());
            report.put("failed_at",Arrays.stream(cause.getStackTrace()).limit(4).map(StackTraceElement::toString).toList());
            if(cause instanceof java.sql.SQLException sql){report.put("sql_state",sql.getSQLState());if(sql.getSQLState()!=null&&sql.getSQLState().startsWith("42"))report.put("sql_diagnostic",sql.getMessage());}
        } finally {
            if(owned)try(var c=source.getConnection();var s=c.createStatement()){s.execute("DROP SCHEMA \""+schema+"\" CASCADE");report.put("temporary_schema_removed",true);}
            catch(Exception failure){report.put("status","cleanup_failed");report.put("temporary_schema",schema);}
        }
        report.put("business_schema_writes",false);report.put("isolated_schema_writes",owned);
        System.out.println(json.writeValueAsString(report));if(!"passed".equals(report.get("status")))System.exit(1);
    }
    private static void equal(ObjectMapper json,Object expected,Object actual){
        try{if(!json.readTree(json.writeValueAsBytes(expected)).equals(json.readTree(json.writeValueAsBytes(actual))))throw new AssertionError("Business result differs");}
        catch(java.io.IOException e){throw new AssertionError(e);}
    }
}
