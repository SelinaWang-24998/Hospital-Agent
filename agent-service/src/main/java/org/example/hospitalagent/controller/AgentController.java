package org.example.hospitalagent.controller;

import jakarta.servlet.http.HttpServletRequest;
import org.example.hospitalagent.client.HospitalApiClient;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/agent")
public class AgentController {
    private final HospitalApiClient hospitalApiClient;

    public AgentController(HospitalApiClient hospitalApiClient) {
        this.hospitalApiClient = hospitalApiClient;
    }

    @GetMapping("/health")
    public ResponseEntity<String> health() {
        return ResponseEntity.ok("hospital-agent-service is running");
    }

    /** Temporary integration probe; this will become query_departments. */
    @GetMapping("/integration/departments")
    public ResponseEntity<String> queryDepartments(
            @RequestHeader(value = "Authorization", required = false) String authorization,
            HttpServletRequest request) {
        if (authorization == null || !authorization.startsWith("Bearer ")) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED)
                    .body("{\"code\":401,\"message\":\"需要用户 JWT\",\"data\":null}");
        }

        return ResponseEntity.ok(hospitalApiClient.queryDepartments(authorization));
    }
}
