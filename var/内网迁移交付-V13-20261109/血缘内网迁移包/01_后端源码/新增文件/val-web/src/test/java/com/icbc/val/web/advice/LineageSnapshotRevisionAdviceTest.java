package com.icbc.val.web.advice;

import org.junit.Assert;
import com.icbc.val.api.lineage.LineageService;
import com.icbc.val.domain.model.lineage.*;
import com.icbc.val.domain.model.lineage.catalog.*;
import com.icbc.val.web.interceptors.LineageSnapshotReadInterceptor;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.mockito.*;
import org.mockito.junit.MockitoJUnitRunner;
import org.springframework.http.MediaType;
import org.springframework.http.server.*;
import org.springframework.mock.web.*;
import java.util.Map;
import static org.mockito.Mockito.*;

@RunWith(MockitoJUnitRunner.class)
public class LineageSnapshotRevisionAdviceTest {
    @Mock private LineageService store;
    @InjectMocks private LineageSnapshotRevisionAdvice advice;

    @Test
    public void testBeforeBodyWritePreservesPinnedReadHeadersWithoutAppendingDuplicates()
            throws Exception {
        Assert.assertTrue(advice.supports(null, null));
        for (String method : new String[] {"GET", "POST"}) {
            var request = new MockHttpServletRequest(method, "/lineage-service/nodes");
            request.setAttribute(LineageSnapshotReadInterceptor.PINNED_READ, Boolean.TRUE);
            var response = new MockHttpServletResponse();
            response.setHeader("X-Lineage-Revision", "3");
            var outgoing = new ServletServerHttpResponse(response);
            var body = Map.of("nodes", 1);
            Assert.assertSame(
                    body,
                    advice.beforeBodyWrite(
                            body,
                            null,
                            MediaType.APPLICATION_JSON,
                            null,
                            new ServletServerHttpRequest(request),
                            outgoing));
            outgoing.getBody().write("{}".getBytes(java.nio.charset.StandardCharsets.UTF_8));
            Assert.assertEquals("3", response.getHeader("X-Lineage-Revision"));
            Assert.assertEquals(1, response.getHeaders("X-Lineage-Revision").size());
        }
        verifyZeroInteractions(store);
    }

    @Test
    public void testBeforeBodyWriteReportsCommittedWriteRevisionBeforeFlushingBody()
            throws Exception {
        when(store.snapshot())
                .thenReturn(
                        new LineageSnapshot(
                                null,
                                null,
                                Map.of(),
                                new CatalogBundle(TableNameMapper.empty(), NameDictionary.empty()),
                                0,
                                new DatabaseRevision("epoch", 4, 4, 0, "published")));
        var request =
                new MockHttpServletRequest("POST", "/lineage-service/catalogs/metadata/publish");
        var response = new MockHttpServletResponse();
        var outgoing = new ServletServerHttpResponse(response);
        var body = Map.of("changed", 1);
        Assert.assertSame(
                body,
                advice.beforeBodyWrite(
                        body,
                        null,
                        MediaType.APPLICATION_JSON,
                        null,
                        new ServletServerHttpRequest(request),
                        outgoing));
        outgoing.getBody().write("{}".getBytes(java.nio.charset.StandardCharsets.UTF_8));
        response.flushBuffer();
        Assert.assertEquals("4", response.getHeader("X-Lineage-Revision"));
        Assert.assertEquals("epoch", response.getHeader("X-Lineage-Epoch"));
        Assert.assertEquals("published", response.getHeader("X-Lineage-Publication"));
    }
}
