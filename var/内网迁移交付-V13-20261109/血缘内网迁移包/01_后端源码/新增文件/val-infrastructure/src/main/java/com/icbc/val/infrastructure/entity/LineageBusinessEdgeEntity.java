package com.icbc.val.infrastructure.entity;
public record LineageBusinessEdgeEntity(String source,String target,long evidence,long matched,long direct,long selected,
        long mapped,long selectedMapped,boolean scoped,long bytes) { }
