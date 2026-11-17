package com.icbc.val.infrastructure.entity;

public record LineageDqcColumnEntity(String id, String tableId, String columnEnName,
        String columnCnName, String columnVersion) { }
