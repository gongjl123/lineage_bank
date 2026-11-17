package com.icbc.val.domain.model.lineage;

import org.junit.Assert;
import org.junit.runner.RunWith;
import org.mockito.junit.MockitoJUnitRunner;

import com.icbc.val.domain.model.lineage.*;
import com.icbc.val.domain.model.lineage.catalog.*;
import com.icbc.val.domain.model.lineage.enums.*;
import com.icbc.val.domain.model.lineage.exception.*;

import java.util.*;
import org.junit.Test;

@RunWith(MockitoJUnitRunner.class)
public class DerivationTest {

    @Test
    public void testConstructor_WithMutableSourceAndLogic() throws Exception {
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
