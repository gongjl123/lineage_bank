package com.icbc.val.common.exception;

import org.junit.Assert;
import org.junit.runner.RunWith;
import org.mockito.junit.MockitoJUnitRunner;

import com.icbc.val.common.exception.LineageStorageException;
import org.junit.Test;

@RunWith(MockitoJUnitRunner.class)
public class LineageStorageExceptionTest {

    @Test
    public void testStorageFailuresPreserveTheirInternalCauseForLogging() {
        var cause = new java.sql.SQLException("connection lost", "08006");
        LineageStorageException failure =
                new LineageStorageException("Cannot read shared state", cause);
        Assert.assertSame(cause, failure.getCause());
        Assert.assertEquals("08006", ((java.sql.SQLException) failure.getCause()).getSQLState());
        Assert.assertEquals("unavailable", new LineageStorageException("unavailable").getMessage());
    }
}
