package com.icbc.val.web.interceptors;

import org.junit.Assert;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.icbc.val.api.lineage.LineageService;
import com.icbc.val.domain.model.lineage.DatabaseRevision;
import com.icbc.val.domain.model.lineage.LineageSnapshot;
import com.icbc.val.domain.model.lineage.catalog.*;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.mockito.*;
import org.mockito.junit.MockitoJUnitRunner;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import java.io.IOException;
import java.util.Map;
import static org.mockito.Mockito.*;

@RunWith(MockitoJUnitRunner.class)
public class LineageSnapshotReadInterceptorTest {
    @Mock private LineageService store;
    @Spy private ObjectMapper json = new ObjectMapper();
    @InjectMocks private LineageSnapshotReadInterceptor interceptor;

    @Test
    public void testPreHandlePinsGetAndPostQueriesUntilCompletion() throws Exception {
        when(store.pinSnapshot()).thenReturn(snapshot());
        for (String method : new String[] {"GET", "POST"}) {
            var request =
                    new MockHttpServletRequest(
                            method, "/icbc/val/lineage-service/asset-lineage/summary");
            request.setContextPath("/icbc/val");
            request.addHeader("X-Lineage-Min-Revision", "3");
            request.addHeader("X-Lineage-Epoch", "epoch");
            var response = new MockHttpServletResponse();
            Assert.assertTrue(interceptor.preHandle(request, response, this));
            Assert.assertEquals(
                    Boolean.TRUE, request.getAttribute(LineageSnapshotReadInterceptor.PINNED_READ));
            Assert.assertEquals("3", response.getHeader("X-Lineage-Revision"));
            Assert.assertEquals("epoch", response.getHeader("X-Lineage-Epoch"));
            Assert.assertEquals("publication", response.getHeader("X-Lineage-Publication"));
            interceptor.afterCompletion(
                    request, response, this, new IllegalStateException("controller failed"));
            Assert.assertNull(request.getAttribute(LineageSnapshotReadInterceptor.PINNED_READ));
        }
        verify(store, times(2)).pinSnapshot();
        verify(store, times(2)).unpinSnapshot();
        verify(store, never()).snapshot();
    }

    @Test
    public void testPreHandleRejectsStaleOrInvalidRevisionAndReleasesImmediately()
            throws Exception {
        when(store.pinSnapshot()).thenReturn(snapshot());
        for (String minimum : new String[] {"4", "-1", "invalid"}) {
            var request = new MockHttpServletRequest("POST", "/lineage-service/nodes");
            request.addHeader("X-Lineage-Min-Revision", minimum);
            var response = new MockHttpServletResponse();
            Assert.assertFalse(interceptor.preHandle(request, response, this));
            Assert.assertEquals(409, response.getStatus());
            Assert.assertEquals("2", response.getHeader("Retry-After"));
            Assert.assertTrue(response.getContentAsString().contains("SNAPSHOT_REFRESHING"));
            Assert.assertNull(request.getAttribute(LineageSnapshotReadInterceptor.PINNED_READ));
        }
        var request = new MockHttpServletRequest("GET", "/lineage-service/nodes");
        request.addHeader("X-Lineage-Epoch", "old");
        Assert.assertFalse(interceptor.preHandle(request, new MockHttpServletResponse(), this));
        verify(store, times(4)).unpinSnapshot();
    }

    @Test
    public void testPreHandleAllowsMissingOrBlankMinimumAndCleansUpWriteFailure() throws Exception {
        when(store.pinSnapshot()).thenReturn(snapshot());
        for (String minimum : new String[] {null, " "}) {
            var request = new MockHttpServletRequest("GET", "/lineage-service/nodes");
            if (minimum != null) {
                request.addHeader("X-Lineage-Min-Revision", minimum);
            }
            var response = new MockHttpServletResponse();
            Assert.assertTrue(interceptor.preHandle(request, response, this));
            interceptor.afterCompletion(request, response, this, null);
        }
        var request = new MockHttpServletRequest("GET", "/lineage-service/nodes");
        request.addHeader("X-Lineage-Epoch", "old");
        var disconnected = mock(jakarta.servlet.http.HttpServletResponse.class);
        doThrow(new IOException("disconnected")).when(disconnected).getOutputStream();
        Assert.assertThrows(
                IOException.class, () -> interceptor.preHandle(request, disconnected, this));
        Assert.assertNull(request.getAttribute(LineageSnapshotReadInterceptor.PINNED_READ));
        verify(store, times(3)).unpinSnapshot();
    }

    @Test
    public void testPreHandleLeavesWritesAndOptionsToTheirHandlers() throws Exception {
        for (String method : new String[] {"POST", "DELETE", "OPTIONS"}) {
            var request = new MockHttpServletRequest(method, "/lineage-service/import-sessions");
            request.addHeader("X-Lineage-Min-Revision", "999");
            var response = new MockHttpServletResponse();
            Assert.assertTrue(interceptor.preHandle(request, response, this));
            interceptor.afterCompletion(request, response, this, null);
            Assert.assertNull(response.getHeader("X-Lineage-Revision"));
        }
        verifyZeroInteractions(store);
    }

    private LineageSnapshot snapshot() {
        return new LineageSnapshot(
                null,
                null,
                Map.of(),
                new CatalogBundle(TableNameMapper.empty(), NameDictionary.empty()),
                0,
                new DatabaseRevision("epoch", 3, 3, 0, "publication"));
    }
}
