package com.icbc.val.web.controller.lineage;

import com.icbc.val.common.exception.LineageStorageException;

import java.util.Map;

import com.icbc.val.common.error.LineageErrorCode;
import com.icbc.val.common.exception.LineageBizException;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import org.springframework.http.HttpStatus;

import org.springframework.web.bind.annotation.*;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/** Test controller stays inside the advice target package. */
public final class LineageErrorFixture {
    private LineageErrorFixture() {
        throw new IllegalStateException("Utility class");
    }

    @RestController
    public static class Probe {
        @GetMapping("/probe/host-business") public Object hostBusiness() {
            throw new com.icbc.val.common.exception.BizException("HOST_EXPECTED", "host business error");
        }
        @GetMapping("/probe/storage") public Object storage() { throw new LineageStorageException("internal-database-details"); }
        @GetMapping("/probe/unexpected") public Object unexpected() { throw new NullPointerException("internal-request-details"); }
        @GetMapping("/probe/parameter") public Object parameter(@RequestParam int limit) { return Map.of("limit", limit); }
        @PostMapping("/probe/write") @ResponseStatus(HttpStatus.ACCEPTED)
        public Object write(@RequestBody Map<String, Object> body) { return Map.of("id", "job-1"); }
        public Object conflict() { throw new LineageBizException(LineageErrorCode.STATE_CONFLICT, "retry"); }
        @PostMapping("/probe/validated")
        public Object validated(@Valid @RequestBody Input input) { return Map.of("name", input.name()); }
    }
    record Input(@NotBlank(message = "name required") String name) { }

}
