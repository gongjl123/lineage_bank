package trial;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.icbc.val.infrastructure.lineage.local.LineageLocalMyBatis;
import com.icbc.val.infrastructure.lineage.local.LineageLocalStorage;
import javax.sql.DataSource;
import org.mybatis.spring.SqlSessionTemplate;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.context.annotation.Bean;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.sqlite.SQLiteDataSource;

@SpringBootApplication(scanBasePackages = {"com.icbc.val.app", "com.icbc.val.infrastructure", "com.icbc.val.web"})
@EnableScheduling
public class LocalTrialApplication {
    public static void main(String[] args) {
        SpringApplication.run(LocalTrialApplication.class, args);
    }

    @Bean
    public jakarta.servlet.Filter trialIdentity(@Value("${lineage.trial.operator:}") String operator) {
        return (request, response, chain) -> {
            if (!operator.isBlank()) {
                request.setAttribute(com.icbc.val.web.audit.context.AuditRequestAttributes.OPERATOR_ID, operator);
                request.setAttribute(com.icbc.val.web.audit.context.AuditRequestAttributes.OPERATOR_NAME, operator);
            }
            chain.doFilter(request, response);
        };
    }

    @Bean(name = "primaryDataSource")
    public DataSource source(@Value("${lineage.database.url}") String url) {
        SQLiteDataSource source = new SQLiteDataSource();
        source.setUrl(url);
        try (var repository = LineageLocalStorage.open(source, "sqlite", "", new ObjectMapper().findAndRegisterModules(), true, "lineage_", false)) {
            var jdbc = new org.springframework.jdbc.core.JdbcTemplate(source);
            if (jdbc.queryForObject("SELECT COUNT(*) FROM lineage_query_state WHERE format_version=5", Integer.class) == 0) {
                var adapter = new com.icbc.val.infrastructure.lineage.converter.LineageDocumentConverter(
                        new com.icbc.val.infrastructure.lineage.parser.LineageJsonParser(),
                        new com.icbc.val.infrastructure.lineage.validator.LineageSchemaValidator(),
                        new com.icbc.val.infrastructure.lineage.validator.LineageSemanticValidator());
                var store = new com.icbc.val.app.api.impl.lineage.LineageServiceImpl(repository, adapter,
                        new com.icbc.val.infrastructure.lineage.sql.DruidValueLineageDecider(),
                        com.icbc.val.domain.model.lineage.catalog.TableNameMapper.empty(),
                        com.icbc.val.domain.model.lineage.catalog.NameDictionary.empty());
                var snapshot = store.snapshot();
                var lease = repository.acquireWrite(java.util.UUID.randomUUID().toString(), 3600000);
                try {
                    repository.publishQueryProjection(snapshot.mapped(), lease, snapshot.revision());
                } finally {
                    repository.releaseWrite(lease);
                }
            }
        }
        return source;
    }

    @Bean
    public SqlSessionTemplate sqlSessionTemplate(DataSource source) {
        return LineageLocalMyBatis.sessions(source);
    }

    @Bean
    public DataSourceTransactionManager transactionManager(DataSource source) {
        return new DataSourceTransactionManager(source);
    }
}
