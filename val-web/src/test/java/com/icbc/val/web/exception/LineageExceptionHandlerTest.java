package com.icbc.val.web.exception;

import org.junit.Assert;
import org.junit.runner.RunWith;
import org.mockito.junit.MockitoJUnitRunner;

import com.icbc.val.api.lineage.LineageImportJobNotFoundException;
import com.icbc.val.api.lineage.LineageUploadException;

import com.icbc.val.common.exception.LineageStorageException;

import com.icbc.val.domain.model.lineage.LineageIssue;
import com.icbc.val.domain.model.lineage.exception.LineagePublicationLimitException;

import com.icbc.val.common.exception.LineageDataValidationException;

import com.icbc.val.web.exception.LineageExceptionHandler;

import org.junit.Test;

import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.util.List;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import org.springframework.web.bind.annotation.*;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@RunWith(MockitoJUnitRunner.class)
public class LineageExceptionHandlerTest {
    @Test
    public void testPublicationLimitReturnsReasonAndErrorCode() {
        var response =
                new LineageExceptionHandler()
                        .publicationLimit(
                                new LineagePublicationLimitException(
                                        "Publication exceeds configured limit"));

        Assert.assertEquals(422, response.getStatusCode().value());
        Assert.assertEquals("LINEAGE_PUBLICATION_LIMIT", response.getBody().getCode());
        Assert.assertEquals("Publication exceeds configured limit", response.getBody().getMsg());
    }

    @Test
    public void testHidesInfrastructureDetailsAndKeepsFrameworkRequestStatuses() throws Exception {
        var mvc =
                MockMvcBuilders.standaloneSetup(
                                new com.icbc.val.web.controller.lineage.LineageErrorFixture.Probe())
                        .setControllerAdvice(new LineageExceptionHandler())
                        .build();
        mvc.perform(get("/probe/host-business"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value("HOST_EXPECTED"))
                .andExpect(jsonPath("$.result").isEmpty());
        mvc.perform(get("/probe/storage"))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.code").value("LINEAGE_STORAGE_UNAVAILABLE"))
                .andExpect(jsonPath("$.error").doesNotExist())
                .andExpect(
                        content()
                                .string(
                                        org.hamcrest.Matchers.not(
                                                org.hamcrest.Matchers.containsString(
                                                        "internal-database-details"))));
        mvc.perform(get("/probe/unexpected"))
                .andExpect(status().isInternalServerError())
                .andExpect(jsonPath("$.code").value("LINEAGE_INTERNAL_ERROR"))
                .andExpect(
                        content()
                                .string(
                                        org.hamcrest.Matchers.not(
                                                org.hamcrest.Matchers.containsString(
                                                        "internal-request-details"))));
        mvc.perform(get("/probe/parameter")).andExpect(status().isBadRequest());
        mvc.perform(get("/probe/parameter?limit=bad")).andExpect(status().isBadRequest());
        mvc.perform(post("/probe/write").contentType("application/json").content("{broken"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("LINEAGE_INVALID_REQUEST"));
        mvc.perform(post("/probe/storage"))
                .andExpect(status().isMethodNotAllowed())
                .andExpect(header().exists("Allow"));
        mvc.perform(post("/probe/write").contentType("text/plain").content("text"))
                .andExpect(status().isUnsupportedMediaType());
        mvc.perform(
                        post("/probe/validated")
                                .contentType("application/json")
                                .content("{\"name\":\"\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.msg").value("name required"));
        mvc.perform(
                        post("/probe/validated")
                                .contentType("application/json")
                                .content("{\"name\":\"valid\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.name").value("valid"));
    }

    @Test
    public void testMapsApplicationExceptionsToStableHttpBodies() {
        LineageExceptionHandler handler = new LineageExceptionHandler();
        Assert.assertEquals(
                503,
                handler.readProjection(
                                new com.icbc.val.domain.model.lineage.exception
                                        .LineageReadProjectionException())
                        .getStatusCode()
                        .value());
        Assert.assertEquals(
                409,
                handler.readVersion(
                                new com.icbc.val.domain.model.lineage.exception
                                        .LineageReadVersionException())
                        .getStatusCode()
                        .value());
        Assert.assertEquals(
                "2",
                handler.readVersion(
                                new com.icbc.val.domain.model.lineage.exception
                                        .LineageReadVersionException())
                        .getHeaders()
                        .getFirst("Retry-After"));
        Assert.assertEquals(
                422,
                handler.readLimit(
                                new com.icbc.val.domain.model.lineage.exception
                                        .LineageReadLimitException("limit"))
                        .getStatusCode()
                        .value());
        LineageIssue issue =
                LineageIssue.of("BAD", "invalid", "a", "root", LineageIssue.Severity.ERROR);
        Assert.assertEquals(
                200,
                handler.validation(new LineageDataValidationException(List.of(issue)))
                        .getStatusCode()
                        .value());
        Assert.assertEquals(
                200,
                handler.jobNotFound(new LineageImportJobNotFoundException("missing"))
                        .getStatusCode()
                        .value());
        Assert.assertEquals(
                200,
                handler.upload(
                                new LineageUploadException(
                                        "busy", LineageUploadException.Status.CONFLICT))
                        .getStatusCode()
                        .value());
        Assert.assertEquals(
                200, handler.conflict(new IllegalStateException("busy")).getStatusCode().value());
        Assert.assertEquals(
                200, handler.invalid(new IllegalArgumentException("bad")).getStatusCode().value());
        Assert.assertEquals(
                503, handler.storage(new LineageStorageException("db")).getStatusCode().value());
    }
}
