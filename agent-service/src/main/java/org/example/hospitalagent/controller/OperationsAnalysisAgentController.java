package org.example.hospitalagent.controller;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import org.example.hospitalagent.agent.OperationsAnalysisAgent;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.time.LocalDate;

/** Runs a read-only operations analysis for an administrator. */
@RestController
@RequestMapping("/api/agent/operations-analysis")
public class OperationsAnalysisAgentController {
    private final OperationsAnalysisAgent agent;

    public OperationsAnalysisAgentController(OperationsAnalysisAgent agent) {
        this.agent = agent;
    }

    @PostMapping
    public ResponseEntity<OperationsAnalysisAgent.Report> analyze(@Valid @RequestBody Request request,
            @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(agent.analyze(request.question(), request.from(), request.to(), authorization));
    }

    public record Request(@NotNull @Size(max = 300) String question, LocalDate from, LocalDate to) {}
}
