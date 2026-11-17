package com.icbc.val.api.lineage.param;

import jakarta.validation.constraints.NotBlank;

public record LineageMetadataPublicationParam(@com.fasterxml.jackson.annotation.JsonAlias("preview_token") @NotBlank String previewToken) { }
