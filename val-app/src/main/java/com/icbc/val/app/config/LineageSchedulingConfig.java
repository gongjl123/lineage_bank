package com.icbc.val.app.config;

import com.icbc.val.api.lineage.LineageImportJobService;
import com.icbc.val.api.lineage.LineageService;
import com.icbc.val.api.lineage.LineageUploadService;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;
import java.time.Duration;
import java.time.Instant;

/** 血缘刷新使用独立调度线程，避免占用宿主业务任务的调度资源。 */
@Configuration
public class LineageSchedulingConfig {
    @Bean(initMethod = "start", destroyMethod = "close")
    public Control lineageControl(
            LineageService store,
            LineageImportJobService jobs,
            LineageUploadService uploads,
            @Value("${lineage.cluster.refresh-interval-millis:30000}") long refreshMillis) {
        return new Control(store, jobs, uploads, refreshMillis);
    }

    /** 不注册为 TaskScheduler Bean，避免成为宿主默认调度器的候选。 */
    public static final class Control implements AutoCloseable {
        private final ThreadPoolTaskScheduler scheduler = new ThreadPoolTaskScheduler();
        private final LineageService store;
        private final LineageImportJobService jobs;
        private final LineageUploadService uploads;
        private final long refreshMillis;

        Control(
                LineageService store,
                LineageImportJobService jobs,
                LineageUploadService uploads,
                long refreshMillis) {
            if (refreshMillis <= 0) {
                throw new IllegalArgumentException("Refresh interval must be positive");
            }
            this.store = store;
            this.jobs = jobs;
            this.uploads = uploads;
            this.refreshMillis = refreshMillis;
            scheduler.setPoolSize(3);
            scheduler.setThreadNamePrefix("lineage-control-");
            scheduler.setWaitForTasksToCompleteOnShutdown(false);
        }

        public void start() {
            scheduler.initialize();
            Instant now = Instant.now();
            scheduler.scheduleWithFixedDelay(
                    store::scheduledRefresh,
                    now.plusMillis(refreshMillis),
                    Duration.ofMillis(refreshMillis));
            scheduler.scheduleWithFixedDelay(
                    jobs::recoverPending, now.plusSeconds(1), Duration.ofSeconds(1));
            scheduler.scheduleWithFixedDelay(
                    uploads::scheduledCleanup, now.plusSeconds(30), Duration.ofSeconds(30));
        }

        @Override
        public void close() {
            scheduler.shutdown();
        }
    }
}
