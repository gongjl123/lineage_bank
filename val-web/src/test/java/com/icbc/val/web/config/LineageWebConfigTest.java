package com.icbc.val.web.config;

import org.junit.Assert;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.icbc.val.api.lineage.LineageService;
import com.icbc.val.domain.model.lineage.*;
import com.icbc.val.domain.model.lineage.catalog.*;
import com.icbc.val.web.interceptors.LineageSnapshotReadInterceptor;
import jakarta.servlet.ServletException;
import org.junit.*;
import org.junit.runner.RunWith;
import org.mockito.*;
import org.mockito.junit.MockitoJUnitRunner;
import org.springframework.context.annotation.*;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.mock.web.MockServletContext;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.context.support.AnnotationConfigWebApplicationContext;
import org.springframework.web.servlet.HandlerInterceptor;
import org.springframework.web.servlet.config.annotation.*;
import java.util.Map;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@RunWith(MockitoJUnitRunner.class)
public class LineageWebConfigTest {
    @Mock private LineageService store;
    @Mock private HandlerInterceptor login;
    private AnnotationConfigWebApplicationContext context;
    private MockMvc mvc;

    @Before
    public void setUp() {
        context = new AnnotationConfigWebApplicationContext();
        context.setServletContext(new MockServletContext());
        context.addBeanFactoryPostProcessor(
                factory -> {
                    factory.registerSingleton("store", store);
                    factory.registerSingleton("login", login);
                    factory.registerSingleton(
                            "snapshot",
                            new LineageSnapshotReadInterceptor(store, new ObjectMapper()));
                });
        context.register(LineageWebConfig.class, HostMvc.class, Endpoints.class);
        context.refresh();
        mvc = MockMvcBuilders.webAppContextSetup(context).build();
    }

    @After
    public void tearDown() {
        if (context != null) {
            context.close();
        }
    }

    @Test
    public void testAddInterceptorsLoginRejectionPrecedesSnapshotCheck() throws Exception {
        when(login.preHandle(any(), any(), any()))
                .thenAnswer(
                        call -> {
                            jakarta.servlet.http.HttpServletResponse response = call.getArgument(1);
                            response.setContentType("application/json;charset=UTF-8");
                            response.getWriter().write("{\"code\":\"555\"}");
                            return false;
                        });
        mvc.perform(
                        post("/icbc/val/lineage-service/asset-lineage/summary")
                                .contextPath("/icbc/val")
                                .header("X-Lineage-Epoch", "stale"))
                .andExpect(status().isOk())
                .andExpect(content().json("{\"code\":\"555\"}"))
                .andExpect(header().doesNotExist("X-Lineage-Revision"));
        verifyZeroInteractions(store);
    }

    @Test
    public void testAddInterceptorsOnlyChecksLineageAfterLoginAndCleansUpFailedRequests()
            throws Exception {
        when(login.preHandle(any(), any(), any())).thenReturn(true);
        when(store.pinSnapshot())
                .thenReturn(
                        new LineageSnapshot(
                                null,
                                null,
                                Map.of(),
                                new CatalogBundle(TableNameMapper.empty(), NameDictionary.empty()),
                                0,
                                new DatabaseRevision("epoch", 3, 3, 0, "published")));
        mvc.perform(
                        post("/icbc/val/lineage-service/asset-lineage/summary")
                                .contextPath("/icbc/val")
                                .header("X-Lineage-Min-Revision", "4"))
                .andExpect(status().isConflict())
                .andExpect(header().string("Retry-After", "2"));
        mvc.perform(
                        post("/lineage-service/asset-lineage/summary")
                                .header("X-Lineage-Min-Revision", "3"))
                .andExpect(status().isOk())
                .andExpect(header().string("X-Lineage-Revision", "3"));
        Assert.assertThrows(
                ServletException.class, () -> mvc.perform(get("/lineage-service/fail")));
        verify(store, times(3)).unpinSnapshot();
        clearInvocations(store);
        mvc.perform(get("/api/host").header("X-Lineage-Epoch", "stale"))
                .andExpect(status().isOk())
                .andExpect(header().doesNotExist("X-Lineage-Revision"));
        mvc.perform(get("/lineage-service-other/nodes"))
                .andExpect(status().isOk())
                .andExpect(header().doesNotExist("X-Lineage-Revision"));
        verifyZeroInteractions(store);
    }

    @Configuration
    @EnableWebMvc
    public static class HostMvc implements WebMvcConfigurer {
        private final HandlerInterceptor login;

        public HostMvc(
                @Qualifier("login")
                        HandlerInterceptor login) {
            this.login = login;
        }

        @Override
        public void addInterceptors(InterceptorRegistry registry) {
            // 与内网 WebConfig 一样，登录拦截器使用默认顺序 0。
            registry.addInterceptor(login).addPathPatterns("/**");
        }
    }

    @RestController
    public static class Endpoints {
        @PostMapping("/lineage-service/asset-lineage/summary")
        public Map<String, Object> summary() {
            return Map.of("summary", true);
        }

        @GetMapping({"/api/host", "/lineage-service-other/nodes"})
        public Map<String, Object> host() {
            return Map.of("host", true);
        }

        @GetMapping("/lineage-service/fail")
        public Object fail() {
            throw new IllegalStateException("controller failed");
        }
    }
}
