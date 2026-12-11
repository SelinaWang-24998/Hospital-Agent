package org.example.hospitalagent.controller;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import org.example.hospitalagent.agent.AgentHistory;
import org.example.hospitalagent.agent.AgentQueryService;
import org.example.hospitalagent.agent.DeepSeekClient;
import org.example.hospitalagent.agent.IntentResult;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import java.util.Map;
import java.util.regex.Pattern;

@RestController
@RequestMapping("/api/agent")
/** 提供健康检查、患者对话、业务确认和内部意图诊断。 */
public class AgentController {
    private static final Pattern QUESTION_MARKS_ONLY = Pattern.compile("[?？\\s\\p{Z}]+");
    private final DeepSeekClient deepSeekClient;
    private final AgentQueryService queryService;
    private final BookingConfirmations bookings;
    private final PatientActionConfirmations patientActions;
    private final AgentHistory history;

    public AgentController(DeepSeekClient deepSeekClient, AgentQueryService queryService,
                           BookingConfirmations bookings, PatientActionConfirmations patientActions,
                           AgentHistory history) {
        this.deepSeekClient = deepSeekClient;
        this.queryService = queryService;
        this.bookings = bookings;
        this.patientActions = patientActions;
        this.history = history;
    }

    /** 返回 Agent 服务存活状态。 */
    @GetMapping("/health")
    public ResponseEntity<String> health() {
        return ResponseEntity.ok("hospital-agent-service is running");
    }

    /** 运行患者对话，为实际医院记录补充可选操作。 */
    @PostMapping(value = "/chat", consumes = MediaType.APPLICATION_JSON_VALUE,
            produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<AgentQueryService.ChatResult> chat(@Valid @RequestBody Request request,
            @RequestHeader(value = "Authorization", required = false) String authorization) {
        validateMessage(request.message());
        var result = queryService.query(request.message(), authorization, request.context());
        var saved = history.save(request.message(), result.reply(), authorization);
        attachOptions(result, authorization);
        result.related().forEach(part -> attachOptions(part, authorization));
        var response = ResponseEntity.ok();
        if (saved.id() != null) response.header("X-Agent-History-Id", saved.id().toString());
        if (saved.unavailable()) response.header("X-Agent-History-Status", "unavailable");
        return response.body(result);
    }

    private void attachOptions(AgentQueryService.ChatResult result, String authorization) {
        bookings.attach(result, authorization);
        patientActions.attach(result, authorization);
    }

    /** 只有点击具体排班的确认按钮才提交医院创建接口。 */
    @PostMapping("/appointments/confirm")
    public Map<String, Object> confirm(@Valid @RequestBody Confirmation request,
            @RequestHeader(value = "Authorization", required = false) String authorization) {
        return Map.of("code", 200, "appointmentId", bookings.confirm(request.confirmToken(), authorization));
    }
    public record Confirmation(@NotBlank String confirmToken) {}

    /** 提交页面中明确确认的一项患者操作。 */
    @PostMapping("/actions/confirm")
    public Map<String, Object> confirmAction(@Valid @RequestBody ActionConfirmation request,
            @RequestHeader(value = "Authorization", required = false) String authorization) {
        return Map.of("code", 200, "message", patientActions.confirm(request.confirmToken(), request.details(), authorization));
    }

    public record ActionConfirmation(@NotBlank String confirmToken, @Size(max = 255) String details) {}

    /** 内部诊断入口：只返回模型识别结果，不调用医院查询工具。 */
    @PostMapping(value = "/intent", consumes = MediaType.APPLICATION_JSON_VALUE,
            produces = MediaType.APPLICATION_JSON_VALUE)
    public Map<String, Object> intent(@Valid @RequestBody Request request) {
        validateMessage(request.message());
        IntentResult result = deepSeekClient.analyze(request.message());
        return Map.of("code", 200, "intent", result.intent(),
                "parameters", result.parameters(), "reply", result.reply());
    }

    /** 拒绝空白或疑似编码损坏的请求，避免无效输入进入模型。 */
    static void validateMessage(String message) {
        if (QUESTION_MARKS_ONLY.matcher(message).matches()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "请输入查询内容。如果发送的是中文，请确认请求体使用 UTF-8 编码。");
        }
    }

    public record Request(@NotBlank String message, @Valid org.example.hospitalagent.agent.ChatContext context) {}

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
