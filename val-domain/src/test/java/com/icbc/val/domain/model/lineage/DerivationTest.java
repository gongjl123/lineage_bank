package com.icbc.val.domain.model.lineage;

import org.junit.Assert;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.mockito.junit.MockitoJUnitRunner;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@RunWith(MockitoJUnitRunner.class)
public class DerivationTest {

    @Test
    public void testConstructorWithMutableSourceAndLogic() throws Exception {
        List<LineageSource> sources = new ArrayList<>(List.of(LineageSource.column("S.T::C", "p")));
        Map<String, Object> logicRow = new LinkedHashMap<>(Map.of("expression", "C"));
        Map<String, Map<String, Object>> logic = new LinkedHashMap<>(Map.of("p", logicRow));
        Derivation derivation = new Derivation("S.O::C", sources, logic, Map.of());
        sources.clear();
        logicRow.put("changed", true);
        Assert.assertEquals(1, derivation.sources().size());
        Assert.assertFalse(derivation.transformLogic().get("p").containsKey("changed"));
    }
}
