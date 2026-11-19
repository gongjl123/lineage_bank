package com.icbc.val.domain.model.lineage.graph;

import org.junit.Assert;
import org.junit.runner.RunWith;
import org.mockito.junit.MockitoJUnitRunner;

import com.icbc.val.domain.model.lineage.ImportScope;
import com.icbc.val.domain.model.lineage.graph.ScopedReference;
import org.junit.Test;
import java.util.List;

@RunWith(MockitoJUnitRunner.class)
public class ScopedReferenceTest {

    @Test
    public void testScopeWithApplicationIsolation() throws Exception {
        var scope = new com.icbc.val.domain.model.lineage.ImportScope("应用", "S", 3);
        String ref = ScopedReference.encode(scope.application(), "S.T::ID");
        Assert.assertEquals("应用", ScopedReference.application(ref));
        Assert.assertEquals("S.T::ID", ScopedReference.plain(ref));
        Assert.assertEquals(
                ScopedReference.encode("应用", "Q.T::ID"), ScopedReference.inScopeOf(ref, "Q.T::ID"));
        Assert.assertEquals("S.T", ScopedReference.encode("", "S.T"));
        Assert.assertEquals("S.T", ScopedReference.encode(null, "S.T"));
        Assert.assertEquals("", ScopedReference.application(null));
        Assert.assertNull(ScopedReference.plain(null));
        Assert.assertThrows(
                IllegalArgumentException.class, () -> ScopedReference.application("@broken"));
        Assert.assertThrows(
                IllegalArgumentException.class, () -> ScopedReference.application("@@S.T"));
    }

    @Test
    public void testApplicationPrefixesRemainReadableAndEscapeOnlyReservedCharacters() {
        Assert.assertEquals("@FSIS@YBT.T::ID", ScopedReference.encode("FSIS", "YBT.T::ID"));
        Assert.assertEquals("@应用@S.T", ScopedReference.encode("应用", "S.T"));
        for (String application :
                List.of("FSIS", "应用", "App", "AB", "46534953", "APP@A::B%40", "A%3A+B")) {
            String reference = ScopedReference.encode(application, "S.T::ID");
            Assert.assertEquals(application, ScopedReference.application(reference));
            Assert.assertEquals("S.T::ID", ScopedReference.plain(reference));
        }
        Assert.assertNotEquals(
                ScopedReference.encode("APP@A", "S.T"), ScopedReference.encode("APP%40A", "S.T"));
        Assert.assertEquals(
                "@APP%40A%3A%3AB%2540@S.T", ScopedReference.encode("APP@A::B%40", "S.T"));
    }
}
