package org.example.hospitalagent.controller;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import org.example.hospitalagent.agent.DeepSeekClient;
import org.example.hospitalagent.agent.IntentResult;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import java.util.Map;
import java.util.regex.Pattern;

/** 第一阶段意图分析入口；暂不自动执行工具或写入业务。 */
@RestController
@RequestMapping("/api/agent")
public class AgentChatController {
    private static final Pattern QUESTION_MARKS_ONLY = Pattern.compile("[?？\\s\\p{Z}]+");

    private final DeepSeekClient client;
    public AgentChatController(DeepSeekClient client) { this.client = client; }

    /** 校验查询文本，再返回意图和参数。 */
    @PostMapping(value="/intent", consumes=MediaType.APPLICATION_JSON_VALUE, produces=MediaType.APPLICATION_JSON_VALUE)
    public Map<String,Object> intent(@Valid @RequestBody Request request) {
        if (QUESTION_MARKS_ONLY.matcher(request.message()).matches()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "请输入查询内容。如果发送的是中文，请确认请求体使用 UTF-8 编码。");
        }
        IntentResult result = client.analyze(request.message());
        return Map.of("code", 200, "intent", result.intent(), "parameters", result.parameters(), "reply", result.reply());
    }
    public record Request(@NotBlank String message) {}
}
