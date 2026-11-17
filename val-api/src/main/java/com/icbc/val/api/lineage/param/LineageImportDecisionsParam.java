package com.icbc.val.api.lineage.param;

public record LineageImportDecisionsParam(
        @jakarta.validation.constraints.Size(max = 5000) java.util.List<@jakarta.validation.constraints.NotNull LineageImportDecisionParam> decisions) { }
