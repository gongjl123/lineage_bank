package com.icbc.val.web.response;

import org.junit.Assert;
import org.junit.runner.RunWith;
import org.mockito.junit.MockitoJUnitRunner;

import com.icbc.val.common.PlainResult;

import com.icbc.val.web.response.LineageErrorResponses;

import org.junit.Test;

import org.springframework.web.bind.annotation.*;

import java.util.Map;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@RunWith(MockitoJUnitRunner.class)
public class LineageErrorResponsesTest {

    @Test
    public void testErrorsUseTheHostResultAndKeepDetails() {
        Map<String, Object> details = Map.of("code", "DENIED", "detail", "denied");
        var error = LineageErrorResponses.failure(details, 409);
        Assert.assertEquals(PlainResult.class, error.getClass());
        Assert.assertSame(details, error.getResult());
        Assert.assertEquals("DENIED", error.getCode());
        Assert.assertEquals("denied", error.getMsg());
        Assert.assertEquals("503", LineageErrorResponses.failure(Map.of(), 503).getCode());
    }
}
