package com.aiagent.sandbox.web;

import com.aiagent.sandbox.api.SandboxExecutionRequest;
import com.aiagent.sandbox.api.SandboxExecutionResponse;
import com.aiagent.sandbox.service.SandboxExecutionService;
import jakarta.validation.Valid;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** 仅供 MCP 服务调用的沙箱任务控制接口。 */
@RestController
@RequestMapping("/internal/v1/sandbox-executions")
public class SandboxExecutionController {

    private final SandboxExecutionService executionService;

    public SandboxExecutionController(SandboxExecutionService executionService) {
        this.executionService = executionService;
    }

    @PostMapping
    public ResponseEntity<SandboxExecutionResponse> create(
        @Valid @RequestBody SandboxExecutionRequest request) {
        SandboxExecutionResponse response = new SandboxExecutionResponse(executionService.create(request));
        return ResponseEntity.accepted().body(response);
    }

    @GetMapping("/{executionId}")
    public SandboxExecutionResponse find(@PathVariable String executionId) {
        return new SandboxExecutionResponse(executionService.findRequired(executionId));
    }

    @DeleteMapping("/{executionId}")
    public SandboxExecutionResponse cancel(@PathVariable String executionId) {
        return new SandboxExecutionResponse(executionService.cancel(executionId));
    }
}
