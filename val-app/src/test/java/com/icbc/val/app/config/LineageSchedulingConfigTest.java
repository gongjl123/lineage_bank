package com.icbc.val.app.config;

import org.junit.Assert;
import org.junit.runner.RunWith;
import org.mockito.junit.MockitoJUnitRunner;

import com.icbc.val.app.api.impl.lineage.LineageImportJobServiceImpl;
import com.icbc.val.app.api.impl.lineage.LineageServiceImpl;
import com.icbc.val.app.api.impl.lineage.LineageUploadServiceImpl;
import org.junit.Test;
import org.mockito.Mock;

@RunWith(MockitoJUnitRunner.class)
public class LineageSchedulingConfigTest {
    @Mock private LineageServiceImpl store;
    @Mock private LineageImportJobServiceImpl jobs;
    @Mock private LineageUploadServiceImpl uploads;

    @Test
    public void testDefaultVersionCheckIntervalIsThirtySeconds() {
        var config = org.mockito.Mockito.spy(new LineageSchedulingConfig());
        try (var context = new org.springframework.context.annotation.AnnotationConfigApplicationContext()) {
            context.registerBean(LineageSchedulingConfig.class, () -> config);
            context.registerBean(LineageServiceImpl.class, () -> store);
            context.registerBean(LineageImportJobServiceImpl.class, () -> jobs);
            context.registerBean(LineageUploadServiceImpl.class, () -> uploads);
            context.refresh();
            org.mockito.Mockito.verify(config).lineageControl(store, jobs, uploads, 30_000L);
        }
    }

    @Test
    public void testOwnsAnIndependentBoundedScheduler() {
        var thread = new java.util.concurrent.atomic.AtomicReference<String>();
        org.mockito.Mockito.doAnswer(
                        invocation -> {
                            thread.set(Thread.currentThread().getName());
                            return null;
                        })
                .when(store)
                .scheduledRefresh();
        var context =
                new org.springframework.context.annotation.AnnotationConfigApplicationContext();
        context.getEnvironment()
                .getPropertySources()
                .addFirst(
                        new org.springframework.core.env.MapPropertySource(
                                "test",
                                java.util.Map.of("lineage.cluster.refresh-interval-millis", "20")));
        context.registerBean(LineageServiceImpl.class, () -> store);
        context.registerBean(LineageImportJobServiceImpl.class, () -> jobs);
        context.registerBean(LineageUploadServiceImpl.class, () -> uploads);
        context.registerBean(
                "hostScheduler",
                org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler.class,
                () -> new org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler());
        context.register(LineageSchedulingConfig.class);
        context.refresh();
        try {
            Assert.assertEquals(
                    1,
                    context.getBeansOfType(org.springframework.scheduling.TaskScheduler.class)
                            .size());
            Assert.assertSame(
                    context.getBean("hostScheduler"),
                    context.getBean(org.springframework.scheduling.TaskScheduler.class));
            org.mockito.Mockito.verify(store, org.mockito.Mockito.timeout(1500).atLeastOnce())
                    .scheduledRefresh();
            org.mockito.Mockito.verify(jobs, org.mockito.Mockito.timeout(2000).atLeastOnce())
                    .recoverPending();
            Assert.assertTrue(thread.get().startsWith("lineage-control-"));
        } finally {
            context.close();
        }
        Assert.assertThrows(
                IllegalArgumentException.class,
                () -> new LineageSchedulingConfig().lineageControl(store, jobs, uploads, 0));
    }
}
