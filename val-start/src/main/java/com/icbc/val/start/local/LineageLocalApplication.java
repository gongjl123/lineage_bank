package com.icbc.val.start.local;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.context.annotation.Import;
import org.springframework.scheduling.annotation.EnableScheduling;

/** 仅用于本地预览和回归验证；增量迁入包不包含此类，内网沿用现有 Application。 */
@SpringBootApplication(
        scanBasePackages = {"com.icbc.val.app", "com.icbc.val.infrastructure", "com.icbc.val.web"})
@Import(LineageLocalDataSourceConfig.class)
@EnableScheduling
public class LineageLocalApplication {

    public static void main(String[] args) {
        var context = SpringApplication.run(LineageLocalApplication.class, args);
        if (context.getEnvironment().getProperty("lineage.bootstrap-only", Boolean.class, false)) {
            context.close();
        }
    }
}
