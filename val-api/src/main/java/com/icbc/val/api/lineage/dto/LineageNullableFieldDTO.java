package com.icbc.val.api.lineage.dto;
import com.fasterxml.jackson.annotation.JsonValue;
/** 包装对象缺失时省略字段；包装对象存在时，允许显式序列化 null。 */
public record LineageNullableFieldDTO<T>(@JsonValue T value) { }
