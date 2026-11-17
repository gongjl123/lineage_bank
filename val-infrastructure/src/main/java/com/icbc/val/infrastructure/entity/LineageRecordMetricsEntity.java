package com.icbc.val.infrastructure.entity;

public record LineageRecordMetricsEntity(long total, long unfiltered, long upstream, long downstream, long internal) { }
