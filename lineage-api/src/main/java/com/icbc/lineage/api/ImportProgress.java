package com.icbc.lineage.api;

/** Actual work completed in the current phase; total zero means indeterminate. */
public record ImportProgress(String phase, long completed, long total, String filename, String message) { }
