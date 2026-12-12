package org.example.hospitalagent.controller;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import org.example.hospitalagent.agent.OperationsWeeklyAgent;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.time.LocalDate;

/** Read-only weekly reporting for authenticated hospital administrators. */
@RestController
@RequestMapping("/api/agent/operations-weekly")
public class OperationsWeeklyAgentController {
    private final OperationsWeeklyAgent agent;

    public OperationsWeeklyAgentController(OperationsWeeklyAgent agent) {
        this.agent = agent;
    }

    @PostMapping("/chat")
    public ResponseEntity<OperationsWeeklyAgent.Brief> ask(@Valid @RequestBody Question request,
            @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(agent.ask(request.question(), request.weekStart(), authorization));
    }

    public record Question(@NotBlank @Size(max = 300) String question, LocalDate weekStart) {}
}
