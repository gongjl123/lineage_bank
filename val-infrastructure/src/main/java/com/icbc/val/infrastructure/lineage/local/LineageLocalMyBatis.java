package com.icbc.val.infrastructure.lineage.local;

import javax.sql.DataSource;
import org.mybatis.spring.SqlSessionFactoryBean;
import org.mybatis.spring.SqlSessionTemplate;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;

/** 仅用于本地独立测试；内网复用既有 sqlSessionFactory/sqlSessionTemplate。 */
public final class LineageLocalMyBatis {
    private LineageLocalMyBatis() {}

    public static SqlSessionTemplate sessions(DataSource source) {
        try {
            // SQLite 在 Spring 已开始事务后无法再启用外键检查。
            // 因此在连接被借出前配置测试数据源；宿主数据库继续使用其正常的外键约束。
            DataSource configured = source;
            while (configured
                            instanceof
                            org.springframework.jdbc.datasource.DelegatingDataSource delegated
                    && delegated.getTargetDataSource() != null) {
                configured = delegated.getTargetDataSource();
            }
            if ("org.sqlite.SQLiteDataSource".equals(configured.getClass().getName())) {
                configured
                        .getClass()
                        .getMethod("setEnforceForeignKeys", boolean.class)
                        .invoke(configured, true);
            }
            var factory = new SqlSessionFactoryBean();
            factory.setDataSource(source);
            factory.setPlugins(new com.github.pagehelper.PageInterceptor());
            factory.setMapperLocations(
                    new PathMatchingResourcePatternResolver()
                            .getResources("classpath*:mybatis/mapper/Lineage*.xml"));
            return new SqlSessionTemplate(factory.getObject());
        } catch (Exception failure) {
            throw new IllegalStateException("Cannot initialize local lineage MyBatis", failure);
        }
    }
}
