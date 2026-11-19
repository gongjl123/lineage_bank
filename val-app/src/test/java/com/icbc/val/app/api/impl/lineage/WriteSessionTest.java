package com.icbc.val.app.api.impl.lineage;

import org.junit.Assert;
import com.icbc.val.domain.model.lineage.WriteLease;
import com.icbc.val.domain.model.lineage.repository.LineageRepository;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.mockito.Mock;
import org.mockito.junit.MockitoJUnitRunner;
import static org.mockito.Mockito.*;

@RunWith(MockitoJUnitRunner.class)
public class WriteSessionTest {
    @Mock private LineageRepository repository;

    @Test
    public void testPrepareCommitRenewsAndReleasesExactLease() {
        WriteLease lease = new WriteLease("operation", 7, 120000);
        when(repository.acquireWrite("operation", 120000)).thenReturn(lease);
        when(repository.renewWrite(lease)).thenReturn(true);
        try (WriteSession session = new WriteSession(repository, "operation", 120000)) {
            Assert.assertEquals("operation", session.operationId());
            session.renew();
            Assert.assertSame(lease, session.prepareCommit());
        }
        verify(repository, times(2)).renewWrite(lease);
        verify(repository).releaseWrite(lease);
    }

    @Test
    public void testLostLeaseRejectsPublicationAndCleanupFailureDoesNotMaskIt() {
        WriteLease lease = new WriteLease("operation", 8, 120000);
        when(repository.acquireWrite("operation", 120000)).thenReturn(lease);
        when(repository.renewWrite(lease)).thenThrow(new IllegalStateException("offline"));
        doThrow(new IllegalStateException("release offline")).when(repository).releaseWrite(lease);
        try (WriteSession session = new WriteSession(repository, "operation", 120000)) {
            session.renew();
            Assert.assertThrows(IllegalStateException.class, session::prepareCommit);
        }
        verify(repository).releaseWrite(lease);
    }
}
