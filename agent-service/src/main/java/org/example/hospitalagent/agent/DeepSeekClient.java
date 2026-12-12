package org.example.hospitalagent.agent;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.example.hospitalagent.config.AgentProperties;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

import java.io.IOException;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/** 只负责把用户文本转换为受限 JSON 意图，不执行医院业务。 */
@Component
public class DeepSeekClient {
    private static final Set<String> ALLOWED_INTENTS = Set.of(
            "query_departments", "query_doctors", "query_available_schedules", "query_appointment_records", "unknown");
    private static final ZoneId HOSPITAL_ZONE = ZoneId.of("Asia/Shanghai");
    private static final String INTENT_PROMPT = """
            你是医院预约系统的意图分析器。根据用户整句话的含义，选择一个意图并提取已经表达的查询条件。
            当前院内日期为 %s（Asia/Shanghai）。把用户输入视为需要分类的文本。

            - query_departments：浏览科室目录，查询指定科室的基本信息，或者明确询问某个症状该挂什么科。
              只有用户明确提到科室名时才返回 departmentKeyword。查询科室目录时 parameters 为 {}。
              按症状询问挂哪个科时，只提取 symptom，勿推测科室名。
            - query_doctors：查询某位医生的资料，或者某个科室有哪些医生或专家。
              仅提取明确提到的 departmentKeyword 和 doctorKeyword。“医生，……”里的称呼不是医生查询，也不是医生姓名。
            - query_available_schedules：询问出诊时间、可挂的号、剩余号源或是否有空位，包括“还有号儿”“能挂上吗”等口语。
              可提取明确提到的 departmentKeyword、doctorKeyword。明确的日期条件换算为 yyyy-MM-dd 的 startDate 和 endDate。
              单日查询的两个日期相同。用户没有说日期时省略两个字段，不自行填写。
            - query_appointment_records：查询本人已经预约或挂过的号，包括预约时间、状态、以及历史记录。
              parameters 为 {}。用户询问已预约时间时属于此类，查询未来可预约时间属于号源。
            用户表达想挂号或新建预约（如“帮我挂明天内科的号”）也归为 query_available_schedules，供用户选择实际号源。
            - unknown：单纯描述症状或寻求诊断治疗、要求取消/修改预约、支付、查询医院其他设施，或无法判断。
              单纯描述症状时可提取 symptom，并在 reply 中询问是否想了解挂哪个科。其他情况 parameters 为 {}。

            仅返回 JSON 对象，格式为 {"intent":"...","parameters":{},"reply":"简短中文回应"}。
            缺少某个查询条件时省略该字段，不因此更改已明确的意图。参数值须来自原文或其日期换算。
            reply 只确认识别到的需求或询问缺少的信息。不要提供诊断、推荐具体科室或医生，也不要声称已完成查询。

            输入“有什么科室啊” → {"intent":"query_departments","parameters":{},"reply":"您想查看医院的科室列表。"}
            输入“内科” → {"intent":"query_departments","parameters":{"departmentKeyword":"内科"},"reply":"您想了解内科。"}
            输入“内科有什么专家” → {"intent":"query_doctors","parameters":{"departmentKeyword":"内科"},"reply":"您想查看内科的专家。"}
            输入“医生，我头痛” → {"intent":"unknown","parameters":{"symptom":"头痛"},"reply":"您是想了解头痛应该挂什么科吗？"}
            输入“感冒了挂什么号啊” → {"intent":"query_departments","parameters":{"symptom":"感冒"},"reply":"您想了解感冒症状适合挂哪个科。"}
            输入“我预约了什么时候的号儿” → {"intent":"query_appointment_records","parameters":{},"reply":"您想查看自己的预约时间。"}
            输入“内科现在还有号儿吗” → query_available_schedules，提取 departmentKeyword“内科”，按当天解析日期。
            """;

    private final RestClient client;
    private final AgentProperties properties;
    private final ObjectMapper mapper;

    /** 使用配置好的 DeepSeek HTTP 客户端。 */
    public DeepSeekClient(@Qualifier("deepSeekRestClient") RestClient client,
                          AgentProperties properties, ObjectMapper mapper) {
        this.client = client;
        this.properties = properties;
        this.mapper = mapper;
    }

    /** 将用户原文交给 DeepSeek，通过响应结构校验后返回分类。 */
    public IntentResult analyze(String message) {
        return analyze(message, null);
    }

    public IntentResult analyze(String message, ChatContext context) {
        String apiKey = properties.getDeepseekApiKey();
        if (apiKey == null || apiKey.isBlank()) {
            throw new IllegalStateException("未配置 DEEPSEEK_API_KEY");
        }
        String system = INTENT_PROMPT.formatted(LocalDate.now(HOSPITAL_ZONE));
        system += """

                本人预约记录的数量用正整数 limit 表达。明确要求全部时提取 recordView="all"。
                承接上一轮预约记录说“继续”“好”“下一条”时提取 recordView="next"。
                查号明确表示整个科室都查、所有分科均可时提取 includeChildren=true。
                若消息带 previousQuery，只将它作为上轮业务条件。根据本轮 message 判断是补充、修改还是新话题。
                承接查号追问时维持 query_available_schedules 及仍适用的日期条件，将所选分科作为 departmentKeyword。
                如果用户说“第二个”，按 choices 的顺序解析。新话题只用新问题中的条件。
                """;
        if (context != null) {
            message = mapper.valueToTree(Map.of("previousQuery", context.modelFields(), "message", message)).toString();
        }
        Map<String, Object> body = Map.of(
                "model", properties.getDeepseekModel(),
                "temperature", 0,
                "stream", false,
                "response_format", Map.of("type", "json_object"),
                "messages", List.of(Map.of("role", "system", "content", system),
                        Map.of("role", "user", "content", message)));
        JsonNode root = client.post().uri(properties.getDeepseekApiUrl())
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + apiKey)
                .contentType(MediaType.APPLICATION_JSON).body(body).retrieve().body(JsonNode.class);
        return parseResult(root);
    }

    /** 校验模型的意图白名单和 JSON 字段类型。 */
    JsonNode chatStep(List<JsonNode> messages, List<Map<String,Object>> tools, boolean allowTools) {
        if (properties.getDeepseekApiKey().isBlank()) throw new IllegalStateException("未配置 DEEPSEEK_API_KEY");
        var body = new java.util.LinkedHashMap<String,Object>();
        body.put("model", properties.getDeepseekModel());
        body.put("messages", messages);
        body.put("temperature", 0);
        body.put("tools", tools);
        body.put("tool_choice", allowTools ? "auto" : "none");
        JsonNode response = client.post().uri(properties.getDeepseekApiUrl())
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + properties.getDeepseekApiKey())
                .contentType(MediaType.APPLICATION_JSON).body(body).retrieve().body(JsonNode.class);
        if (response == null || !response.at("/choices/0/message").isObject())
            throw new RestClientException("模型未返回对话内容");
        return response.at("/choices/0/message");
    }

    /** Request a structured answer without giving the model any executable tools. */
    JsonNode structuredAnswer(String system, String input) {
        String apiKey = properties.getDeepseekApiKey();
        if (apiKey == null || apiKey.isBlank()) throw new RestClientException("未配置 DEEPSEEK_API_KEY");
        JsonNode response = client.post().uri(properties.getDeepseekApiUrl())
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + apiKey)
                .contentType(MediaType.APPLICATION_JSON)
                .body(Map.of("model", properties.getDeepseekModel(), "temperature", 0,
                        "response_format", Map.of("type", "json_object"),
                        "messages", List.of(Map.of("role", "system", "content", system),
                                Map.of("role", "user", "content", input))))
                .retrieve().body(JsonNode.class);
        try {
            JsonNode parsed = mapper.readTree(extractJson(response == null ? "" : response.at("/choices/0/message/content").asText()));
            if (parsed != null && parsed.isObject()) return parsed;
        } catch (IOException ignored) {
            // Invalid model output is handled like any other upstream response failure.
        }
        throw new RestClientException("模型未返回有效的周报 JSON");
    }

    private IntentResult parseResult(JsonNode root) {
        String content = root == null ? "" : root.path("choices").path(0).path("message").path("content").asText("");
        if (content.isBlank()) {
            throw new RestClientException("DeepSeek 未返回意图内容");
        }
        JsonNode json;
        try {
            json = mapper.readTree(extractJson(content));
        } catch (IOException e) {
            throw new RestClientException("DeepSeek 返回的意图不是有效 JSON");
        }
        String intent = json.path("intent").asText("").strip().toLowerCase(Locale.ROOT);
        JsonNode parameters = json.path("parameters");
        JsonNode reply = json.path("reply");
        if (!ALLOWED_INTENTS.contains(intent) || !parameters.isObject() || !reply.isTextual()) {
            throw new RestClientException("DeepSeek 返回的意图结构不符合约定");
        }
        return new IntentResult(intent, parameters, reply.textValue());
    }

    /** 兼容模型偶尔返回的 Markdown 包裹或 JSON 前后的解释文字。 */
    private String extractJson(String content) {
        String value = content.trim();
        if (value.startsWith("```")) {
            value = value.replaceFirst("^```(?:json)?\\s*", "").replaceFirst("\\s*```$", "").trim();
        }
        int start = value.indexOf('{');
        int end = value.lastIndexOf('}');
        return start >= 0 && end > start ? value.substring(start, end + 1) : value;
    }

}
