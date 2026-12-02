package com.icbc.val.api.lineage.param;

import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.util.List;

public record LineageImportDecisionsParam(
        @Size(max = 5000) List<@NotNull LineageImportDecisionParam> decisions) { }
