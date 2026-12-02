package com.icbc.val.api.lineage.param;

import com.fasterxml.jackson.annotation.JsonAlias;
import jakarta.validation.constraints.NotBlank;

public record LineageMetadataPublicationParam(@JsonAlias("preview_token") @NotBlank String previewToken) { }
