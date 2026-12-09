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
/* Agent 基础状态和早期后端联通探针接口。 */
public class AgentController {
    private final HospitalApiClient hospitalApiClient;

    /** 注入医院 API 客户端。 */
    public AgentController(HospitalApiClient hospitalApiClient) {
        this.hospitalApiClient = hospitalApiClient;
    }

    /** 返回 Agent 服务存活状态。 */
    @GetMapping("/health")
    public ResponseEntity<String> health() {
        return ResponseEntity.ok("hospital-agent-service is running");
    }

    /* 早期科室联通探针，现由正式只读工具替代；暂时注释保留便于回溯。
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
    */
}
