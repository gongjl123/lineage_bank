package com.icbc.val.domain.model.lineage.graph;

import com.icbc.val.domain.model.lineage.LineageSource;
import org.junit.Test;

import java.util.List;
import java.util.Map;

import static org.junit.Assert.*;

public class ValueLineageDeciderTest {
    @Test
    public void testDefaultImplementations() {
        ValueLineageDecider decider = new TestDecider();
        Map<String, Object> relation = Map.of("field", "value");
        assertFalse(decider.suppliesTargetValue(relation));
        assertEquals("", decider.businessReference(Map.of(), "expr"));
        assertEquals("", decider.businessLiteral("expr"));
        assertFalse(decider.provesBusinessPassthrough(Map.of(), "src", "label"));
        assertFalse(decider.canReuseAssessmentForProjection());

        ValueLineageDecision decision = decider.assess(relation);
        assertFalse(decision.suppliesTargetValue());
        assertEquals("json_explicit", decision.status());

        List<ValueLineageDecision> decisions = decider.assessDerivation(List.of(relation), Map.of());
        assertEquals(1, decisions.size());
        assertFalse(decisions.get(0).suppliesTargetValue());
    }

    @Test
    public void testBusinessValuePlanWithLiteral() {
        ValueLineageDecider decider = new LiteralDecider("literal_value");
        Map<String, Object> plan = decider.businessValuePlan(Map.of(), "expr", List.of());
        assertEquals("literal", plan.get("op"));
        assertEquals("literal_value", plan.get("value"));
    }

    @Test
    public void testBusinessValuePlanWithReference() {
        ValueLineageDecider decider = new ReferenceDecider("S.T::ID");
        Map<String, Object> plan = decider.businessValuePlan(Map.of(), "expr", List.of());
        assertEquals("ref", plan.get("op"));
        assertEquals("S.T::ID", plan.get("ref"));
    }

    @Test
    public void testBusinessValuePlanUnknown() {
        ValueLineageDecider decider = new ValueLineageDecider() {
            @Override
            public boolean suppliesTargetValue(Map<String, Object> relation) {
                return false;
            }
        };
        Map<String, Object> plan = decider.businessValuePlan(Map.of(), "expr", List.of());
        assertEquals("unknown", plan.get("op"));
    }

    private static class TestDecider implements ValueLineageDecider {
        @Override
        public boolean suppliesTargetValue(Map<String, Object> relation) {
            return false;
        }
    }

    private static class LiteralDecider implements ValueLineageDecider {
        private final String literal;

        LiteralDecider(String literal) {
            this.literal = literal;
        }

        @Override
        public boolean suppliesTargetValue(Map<String, Object> relation) {
            return true;
        }

        @Override
        public String businessLiteral(String expression) {
            return literal;
        }
    }

    private static class ReferenceDecider implements ValueLineageDecider {
        private final String reference;

        ReferenceDecider(String reference) {
            this.reference = reference;
        }

        @Override
        public boolean suppliesTargetValue(Map<String, Object> relation) {
            return true;
        }

        @Override
        public String businessReference(Map<String, Object> logic, String expression) {
            return reference;
        }
    }
}
