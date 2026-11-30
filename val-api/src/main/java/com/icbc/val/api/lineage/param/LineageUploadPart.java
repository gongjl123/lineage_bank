package com.icbc.val.api.lineage.param;

import java.io.IOException;
import java.io.InputStream;
import java.util.Objects;

/** 一份分组上传正文及其在上传清单中的位置。 */
public record LineageUploadPart(int index, Source input, long declaredLength) {
    public LineageUploadPart {
        Objects.requireNonNull(input, "input");
    }

    @FunctionalInterface
    public interface Source {
        InputStream open() throws IOException;
    }
}
