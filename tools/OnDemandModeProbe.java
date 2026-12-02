import com.fasterxml.jackson.databind.ObjectMapper;
import com.icbc.val.app.api.impl.lineage.*;
import com.icbc.val.api.lineage.param.LineageDocumentSelectionParam;
import com.icbc.val.domain.model.lineage.*;
import com.icbc.val.domain.model.lineage.catalog.*;
import com.icbc.val.domain.model.lineage.enums.BusinessLine;
import com.icbc.val.domain.model.lineage.exception.LineagePublicationLimitException;
import com.icbc.val.infrastructure.lineage.local.*;
import com.icbc.val.infrastructure.lineage.repository.impl.*;
import com.icbc.val.infrastructure.lineage.converter.LineageDocumentConverter;
import com.icbc.val.infrastructure.lineage.parser.LineageJsonParser;
import com.icbc.val.infrastructure.lineage.sql.DruidValueLineageDecider;
import com.icbc.val.infrastructure.lineage.validator.*;
import org.springframework.jdbc.datasource.*;
import java.nio.file.*;
import java.util.*;

/** Small fixture only. Owns a random schema; never migrates or writes the supplied business schema. */
public class OnDemandModeProbe {
    public static void main(String[] args) throws Exception {
        var json=new ObjectMapper().findAndRegisterModules();var config=json.readTree(System.in);
        int initial=37;
        var source=new DriverManagerDataSource(config.path("jdbc_url").asText(),config.path("username").asText(),config.path("password").asText());
        source.setDriverClassName("org.postgresql.Driver");
        String schema="lineage_mode_"+UUID.randomUUID().toString().replace("-","");boolean owned=false;
        var report=new LinkedHashMap<String,Object>();
        try {
            try(var c=source.getConnection();var s=c.createStatement()){s.execute("CREATE SCHEMA \""+schema+"\"");owned=true;}
            var repository=LineageLocalStorage.open(source,"gaussdb",schema,json,true,"lineage_",false);
            var adapter=new LineageDocumentConverter(new LineageJsonParser(),new LineageSchemaValidator(),new LineageSemanticValidator());
            var decider=new DruidValueLineageDecider();
            var seed=new LineageServiceImpl(repository,adapter,decider,TableNameMapper.empty(),NameDictionary.empty());
            List<ImportFile> seeds=new ArrayList<>();seeds.add(new ImportFile(BusinessLine.EAST,"business.json",Files.readString(Path.of("val-app/src/test/resources/business-scope.json"))));
            for(int index=1;index<initial;index++)seeds.add(new ImportFile(BusinessLine.EAST,"page-"+index+".json",
                    "{\"schema_version\":\"1.0\",\"dataset_id\":\"page-"+index+"\",\"script_name\":\"page.sql\",\"derivations\":[{\"target\":\"S.PAGE"+index+"::X\",\"sources\":[],\"transform_logic\":{}}]}"));
            seed.importFiles(seeds,false);
            try(var c=source.getConnection();var s=c.createStatement()) {
                s.execute("SET search_path TO \""+schema+"\"");
                for(String name:List.of("映射查询投影V1.sql","查询投影V1升级V2.sql","查询投影V2升级V3.sql","查询明细索引精简.sql","查询投影V3升级V4.sql"))
                    for(String sql:Files.readString(Path.of("deploy",name)).split(";"))if(!sql.isBlank())s.execute(sql);
            }
            var lease=repository.acquireWrite("initial",120000);
            try{repository.publishQueryProjection(seed.snapshot().mapped(),lease,repository.revision());}finally{repository.releaseWrite(lease);}
            var reads=new LineageReadRepositoryImpl(source,LineageLocalMyBatis.sessions(source),new DataSourceTransactionManager(source),"gaussdb",schema,"lineage_",new com.icbc.val.infrastructure.lineage.repository.LineageReadLimitsDO(10000,16*1024*1024,30));
            var mode=new LineageServiceImpl(repository,adapter,decider,TableNameMapper.empty(),NameDictionary.empty(),"on-demand",reads,LineagePublicationLimitsDO.defaults());
            unloaded(mode);report.put("metadata_only_startup",true);
            var second=new LineageServiceImpl(repository,adapter,decider,TableNameMapper.empty(),NameDictionary.empty(),"on-demand",reads,LineagePublicationLimitsDO.defaults());
            var limited=new LineageServiceImpl(repository,adapter,decider,TableNameMapper.empty(),NameDictionary.empty(),"on-demand",reads,new LineagePublicationLimitsDO(1,536870912,500000,2000000,300));
            if(mode.importFiles(seeds,true).unchanged()!=initial)throw new AssertionError("Full preparation differs");
            var file=new ImportFile(BusinessLine.EAST,"added.json","""
                {"schema_version":"1.0","dataset_id":"added","script_name":"added.sql","derivations":[
                 {"target":"S.ADDED::X","sources":[{"kind":"column","ref":"S.ORG::X","path":"p"}],"transform_logic":{}}]}
                """);
            var before=repository.revision();
            try{limited.importFiles(List.of(file),false);throw new AssertionError("Candidate limit was ignored");}catch(LineagePublicationLimitException expected){}
            if(!before.equals(repository.revision()))throw new AssertionError("Rejected publication changed data");unloaded(limited);
            mode.importFiles(List.of(file),false);unloaded(mode);
            if(!second.refreshIfChanged())throw new AssertionError("Second instance did not refresh");unloaded(second);
            var query=new LineageQueryServiceImpl(mode,reads,false,false,false,false,"on-demand");
            if(query.stats("mapped").documents()!=initial+1)throw new AssertionError("Import count differs");
            mode.importFiles(List.of(file),false);unloaded(mode);
            var row=reads.read(repository.revision(),s->s.storedDocuments(List.of("east:added")).get(0));
            var selected=List.of(new LineageDocumentSelectionParam(row.id(),row.hash()));
            var move=mode.previewReassignment(selected,BusinessLine.YBT);mode.reassign(selected,BusinessLine.YBT,move.previewToken());unloaded(mode);
            var patch=Map.<String,Object>of("format_version",1,"mappings",List.of(Map.of("source","S.A","target","S.B")));
            mode.publishCatalog(patch,mode.previewCatalog(patch).previewToken());unloaded(mode);
            mode.deleteDocuments(new LineageDocumentIds(List.of("ybt:added")));unloaded(mode);
            var rollback=new LineageServiceImpl(repository,adapter,decider,TableNameMapper.empty(),NameDictionary.empty());
            var old=new LineageQueryServiceImpl(rollback);
            equal(json,old.graph("column:S.ORG::X","both",new com.icbc.val.domain.model.lineage.query.LineageTraversalDO(4,30,true,30),"保函","mapped"),query.graph("column:S.ORG::X","both",new com.icbc.val.domain.model.lineage.query.LineageTraversalDO(4,30,true,30),"保函","mapped"));
            if(rollback.snapshot().documents().size()!=initial)throw new AssertionError("Snapshot rollback cannot read new writes");
            report.put("publication_import_delete_reassign_catalog","passed");report.put("second_instance_metadata_refresh","passed");
            report.put("budget_rejection","passed");report.put("snapshot_rollback","passed");report.put("status","passed");
            report.put("scope","isolated small fixture; not a heap or container capacity benchmark");
            report.put("engine","memory");report.put("initial_documents",initial);
        }catch(Throwable failure){
            report.put("status","failed");report.put("failure_type",failure.getClass().getName());
            Throwable cause=failure;while(cause.getCause()!=null)cause=cause.getCause();
            report.put("root_failure_type",cause.getClass().getName());report.put("failed_at",Arrays.stream(cause.getStackTrace()).limit(4).map(StackTraceElement::toString).toList());
            if(cause instanceof java.sql.SQLException sql){report.put("sql_state",sql.getSQLState());if(sql.getSQLState()!=null&&sql.getSQLState().startsWith("42"))report.put("sql_diagnostic",sql.getMessage());}
            if(cause instanceof AssertionError)report.put("assertion",cause.getMessage());
        }finally{
            if(owned)try(var c=source.getConnection();var s=c.createStatement()){s.execute("DROP SCHEMA \""+schema+"\" CASCADE");report.put("temporary_schema_removed",true);}
            catch(Exception failure){report.put("status","cleanup_failed");report.put("temporary_schema",schema);}
        }
        report.put("business_schema_writes",false);report.put("isolated_schema_writes",owned);
        System.out.println(json.writeValueAsString(report));if(!"passed".equals(report.get("status")))System.exit(1);
    }
    private static void unloaded(LineageServiceImpl store){if(store.snapshot().raw()!=null||store.snapshot().mapped()!=null||!store.snapshot().documents().isEmpty())throw new AssertionError("Resident graph retained");}
    private static void equal(ObjectMapper json,Object expected,Object actual) throws Exception {if(!json.readTree(json.writeValueAsBytes(expected)).equals(json.readTree(json.writeValueAsBytes(actual))))throw new AssertionError("Snapshot/on-demand graph differs");}
}
