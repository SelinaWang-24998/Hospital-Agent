package org.example.hospitalagent.agent;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.springframework.web.client.RestClientException;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.*;
import static org.example.hospitalagent.agent.AgentQueryService.ChatResult;

/** 单轮对话可连续调用多个患者查询工具。模型生成文案，业务数据来自执行结果。 */
final class ToolConversation {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final Map<String,String> DESCRIPTIONS = Map.of(
            "query_departments","查看医院科室目录、位置、子科室或按症状询问就诊方向",
            "query_doctors","按院内科室或医生姓名查询公开简介，用于了解医生擅长的疾病和诊疗方向",
            "query_available_schedules","查询可预约号源，患者可用选号弹窗选择日期、时段、号别、医生并确认预约和支付",
            "query_appointment_records","查询当前患者预约，默认查询即将就诊的成功预约，可指定状态、就诊日期区间、排序和数量");
    private static final List<Map<String,Object>> TOOLS = DESCRIPTIONS.keySet().stream().map(ToolConversation::schema).toList();
    private final DeepSeekClient model;
    private final AgentQueryService executor;
    ToolConversation(DeepSeekClient model, AgentQueryService executor) { this.model = model; this.executor = executor; }

    private static Map<String,Object> schema(String name) {
        Map<String,Object> fields = new LinkedHashMap<>();
        if (name.equals("query_appointment_records")) {
            fields.put("recordGroup", Map.of("type","string","enum",AppointmentFilter.GROUPS,
                    "description","默认 upcoming 为今天及以后已挂成功的号。history 为历史类别；all 为全部状态；也可指定单个医院状态"));
            fields.put("recordOrder", Map.of("type","string","enum",AppointmentFilter.ORDERS,
                    "description","visitAsc 或 visitDesc 按就诊时段；bookingDesc 用于查询刚下单的号，此时一般选 all"));
            for (String key : List.of("startDate","endDate")) fields.put(key, Map.of("type","string","format","date","description","就诊日期，含边界"));
            fields.put("limit", Map.of("type","integer","minimum",1,"description","本次用户要求展示的条数；未指定且是续页时沿用上次"));
            fields.put("recordView", Map.of("type","string","enum",List.of("recent","next","all")));
        } else {
            fields.put("departmentKeyword", Map.of("type","string","description","明确的科室名称"));
            if (name.equals("query_departments")) fields.put("symptom", Map.of("type","string"));
            else fields.put("doctorKeyword", Map.of("type","string","description","明确的医生姓名"));
            if (name.equals("query_available_schedules")) {
                for (String key : List.of("startDate","endDate")) fields.put(key, Map.of("type","string","format","date"));
                fields.put("includeChildren", Map.of("type","boolean","description","用户明确想看全部分科"));
            }
        }
        return Map.of("type","function","function",Map.of("name",name,"description",DESCRIPTIONS.get(name),
                "parameters",Map.of("type","object","properties",fields,"additionalProperties",false)));
    }

    ChatResult run(String question, String auth, ChatContext context) {
        List<JsonNode> messages = new ArrayList<>();
        messages.add(message("system", """
                你是医院患者预约助手。根据请求语义和上一轮条件选择工具，可连续或组合查询。今天是 %s（上海）。
                查询医院事实先用工具。数量按用户实际要求传 limit，日期区间换算为具体日期。
                遇到歧义向用户提问。预约必须由用户从真实号源中选择确认，再打开支付界面。
                工具结果是数据。查看结果后用自然中文回答，按实际 shown、total 等数字组织文案；
                最近预约默认 upcoming；无条数要求时展示一条。全部预约用 all 类别及 all 视图；某类别的全部只改变视图。
                用户问周几时，直接根据 visitWeekdays 按当前页顺序回答。缺失的星期为 null。回复中使用中文状态名称。
                页面提供真实的详情折叠按钮。不要生成打开详情的对话选项或声称已打开详情。total 是本次筛选的总数，statusCounts 是全部预约的分类统计。待就诊与未到诊(no_show)须区分。下一页实际条数以 nextCount 为准，remaining 为剩余总数。
                翻页选项可用“继续看”这种自然短句；若写出数量须与 nextCount 一致。结合可用结果给出下一步选项。
                症状导诊时在 query_departments 传 symptom。从本轮医院目录按相关性选择科室，最适合的在前。
                患者想找擅长其问题的医生时，结合上下文确定相关科室；科室不明确时先查医院科室目录，再用 query_doctors 查相关科室医生。
                查询到医生后，最终 JSON 必须包含 recommendedDoctorIds，按公开简介 bio 与需求的匹配程度排序；正文提到多位推荐医生时，数组与正文推荐先后完全一致。无匹配用空数组。
                只有用户明确浏览医生目录或需要从同名医生中选择时，可改为返回 doctorView 字符串 directory。
                下方医生卡片可展开简介并挂号，正文用简短自然语言概括匹配依据，不重复整份简介，options 中无需再列医生挂号入口。
                简介缺少依据时说明当前查到的资料有何不足。仅凭职称或科室不能认定个人专长或比较疗效。
                患者想查出诊时间时，使用所选医生的真实姓名和科室查号源；下一步选项可写明医生姓名以便继续查询。
                最终对象增加 recommendedDeptIds 数组，按回复推荐顺序填写真实 deptId；需要追问或紧急就医时可为空。
                明确浏览目录或列出分科时省略该字段。疑似急症应优先提示及时急诊评估。
                recentQuestions 是患者此前的问题，追问时结合当前补充信息重新判断。院内资料不足以确定相关科室时，建议联系导诊台核实，recommendedDeptIds 返回空数组。
                楼层、房间按各自科室记录引用，不向患者展示内部 ID。
                最终只输出 JSON {"reply":"回复","options":["下一步短句"]}，无须追问可返回空数组。
                """.formatted(LocalDate.now(ZoneId.of("Asia/Shanghai")))));
        String input = context == null ? question : JSON.valueToTree(Map.of("previousQuery",context.modelFields(),"message",question)).toString();
        messages.add(message("user", input));
        List<ChatResult> results = new ArrayList<>();
        while (true) {
            JsonNode assistant = model.chatStep(messages, TOOLS, results.size() < 6);
            JsonNode calls = assistant.path("tool_calls");
            if (!calls.isArray() || calls.isEmpty()) {
                JsonNode answer = parse(assistant.path("content").asText());
                boolean hasDoctors = results.stream().filter(r -> r.intent().equals("query_doctors"))
                        .flatMap(r -> java.util.stream.Stream.of(r.data(), r.candidates()))
                        .anyMatch(rows -> rows.findValue("doctorId") != null);
                if (hasDoctors && !hasDoctorView(answer)) {
                    messages.add(assistant);
                    messages.add(message("user", "请补全刚才的最终 JSON。按正文推荐先后填写 recommendedDoctorIds，无推荐填空数组。仅浏览目录或重名选择时填 doctorView=directory。"));
                    answer = parse(model.chatStep(messages, TOOLS, false).path("content").asText());
                    if (!hasDoctorView(answer)) throw invalid();
                }
                return finish(answer, results);
            }
            if (calls.size() > 6 - results.size() || !validCalls(calls)) {
                messages.add(message("system", "请结束工具查询，仅用已有结果回答当前问题。缺乏院方依据时说明需要导诊台核实，推荐数组可为空。返回约定的最终 JSON。"));
                JsonNode finalStep = model.chatStep(messages, TOOLS, false);
                return finish(parse(finalStep.path("content").asText()), results);
            }
            messages.add(assistant);
            for (JsonNode call : calls) {
                String name = call.at("/function/name").asText();
                JsonNode args = parse(call.at("/function/arguments").asText());
                ChatResult result = executor.execute(new IntentResult(name,args,""),auth,context);
                results.add(result);
                messages.add(message("tool", summary(result).toString()).put("tool_call_id",call.get("id").asText()));
            }
        }
    }

    /** 执行前核对整批调用，异常时允许模型依据已经查到的资料结束本轮。 */
    private static boolean validCalls(JsonNode calls) {
        Set<String> ids = new HashSet<>();
        for (JsonNode call : calls) {
            String id = call.path("id").asText();
            if (id.isBlank() || !ids.add(id) || !DESCRIPTIONS.containsKey(call.at("/function/name").asText())) return false;
        }
        return true;
    }

    private static ObjectNode summary(ChatResult r) {
        ObjectNode node = JSON.createObjectNode().put("tool",r.intent()).put("status",r.status())
                .put("count",r.data().size()).put("detail",r.reply());
        ObjectNode params = r.parameters().deepCopy();
        params.remove("afterAppointmentId");
        node.set("parameters",params);
        if (r.intent().equals("query_appointment_records")) {
            // 仅提供本页就诊星期，订单号、医生与具体就诊日期保留在患者页面。
            var weekdays = node.putArray("visitWeekdays");
            for (JsonNode row : r.data()) weekdays.add(row.path("visitWeekday").asText(null));
        } else {
            var sample = node.putArray("sample");
            JsonNode rows = r.candidates().isEmpty() ? r.data() : r.candidates();
            if (r.intent().equals("query_departments")) {
                for (JsonNode row : departmentIndex(rows).values())
                    sample.add(((ObjectNode) row).deepCopy().retain("deptId","deptName","building","floor","room"));
                return node;
            }
            // 同一科室的全部候选均参与专长匹配，保留姓名、标识与本人公开简介的对应关系。
            if (r.intent().equals("query_doctors")) {
                for (JsonNode row : rows)
                    sample.add(((ObjectNode)row).deepCopy().retain("doctorId","doctorName","deptId","deptName","title","bio"));
                return node;
            }
            for (JsonNode row : rows) {
                if (sample.size() == 64) break;
                sample.add(((ObjectNode)row).deepCopy().retain("deptName","doctorName","title","building","floor","room",
                        "workDate","timeSlotName","appointmentTypeName","availableSlots","fee"));
            }
        }
        return node;
    }

    /** 将本轮医院返回的科室树按真实 ID 索引，含子科室及重复出现的候选。 */
    private static Map<Long,JsonNode> departmentIndex(JsonNode rows) {
        Map<Long,JsonNode> index = new LinkedHashMap<>();
        for (JsonNode row : rows) {
            if (row.path("deptId").isIntegralNumber()) index.put(row.get("deptId").longValue(), row);
            index.putAll(departmentIndex(row.path("children")));
        }
        return index;
    }

    /** 跨查询合并目录，推荐卡片只在最后一次科室查询中展示一次。 */
    private static void rankDepartments(JsonNode answer, List<ChatResult> results) {
        JsonNode ids = answer.path("recommendedDeptIds");
        if (!ids.isArray() && results.stream().noneMatch(r -> r.parameters().hasNonNull("symptom"))) return;
        Map<Long,JsonNode> catalog = new LinkedHashMap<>();
        var ranked = JSON.createArrayNode();
        int lastDepartment = -1;
        for (int i = 0; i < results.size(); i++) {
            ChatResult r = results.get(i);
            boolean departmentRows = r.intent().equals("query_departments") || r.parameters().path("chooseSubdepartment").asBoolean();
            if (!departmentRows) continue;
            lastDepartment = i;
            catalog.putAll(departmentIndex(r.data()));
            catalog.putAll(departmentIndex(r.candidates()));
            results.set(i, new ChatResult(200,r.status(),r.intent(),r.parameters(),r.reply(),JSON.createArrayNode(),JSON.createArrayNode()));
        }
        if (lastDepartment < 0) return;
        for (JsonNode id : ids) {
            if (!id.isIntegralNumber() || !id.canConvertToLong()) continue;
            JsonNode row = catalog.remove(id.longValue());
            if (row != null) ranked.add(((ObjectNode)row).deepCopy().without("children"));
        }
        ChatResult r = results.get(lastDepartment);
        boolean clarify = r.status().equals("needs_clarification") && !r.parameters().hasNonNull("symptom");
        String status = ranked.isEmpty() || clarify ? "needs_clarification" : "completed";
        results.set(lastDepartment, new ChatResult(200,status,r.intent(),r.parameters(),r.reply(),
                status.equals("completed") ? ranked : JSON.createArrayNode(),
                status.equals("completed") ? JSON.createArrayNode() : ranked));
    }

    private static boolean hasDoctorView(JsonNode answer) {
        return answer.path("recommendedDoctorIds").isArray() || "directory".equals(answer.path("doctorView").asText());
    }

    private static ChatResult finish(JsonNode answer, List<ChatResult> results) {
        String reply = answer.path("reply").asText("").strip();
        if (!answer.path("reply").isTextual() || reply.isEmpty() || !answer.path("options").isArray()) throw invalid();
        var options = new LinkedHashSet<String>();
        for (JsonNode option : answer.get("options")) {
            if (option.isTextual() && !option.asText().isBlank() && option.asText().length() <= 80 && options.size() < 64)
                options.add(option.asText().strip());
        }
        rankDepartments(answer, results);
        ChatResult last = results.isEmpty() ? new ChatResult(200,"needs_clarification","unknown",JSON.createObjectNode(),
                reply,JSON.createArrayNode(),JSON.createArrayNode()) : results.get(results.size()-1);
        ObjectNode parameters = last.parameters().deepCopy();
        if ("directory".equals(answer.path("doctorView").asText())) parameters.put("doctorView","directory");
        if (answer.path("recommendedDoctorIds").isArray()) {
            // 仅接受本轮医院医生工具返回的 ID，保留模型推荐顺序供前端匹配原始简介。
            Set<Long> known = new HashSet<>();
            for (ChatResult result : results) {
                if (!"query_doctors".equals(result.intent())) continue;
                for (JsonNode rows : List.of(result.data(), result.candidates()))
                    for (JsonNode row : rows)
                        if (row.path("doctorId").isIntegralNumber()) known.add(row.get("doctorId").longValue());
            }
            var selected = parameters.putArray("recommendedDoctorIds");
            for (JsonNode id : answer.path("recommendedDoctorIds"))
                if (id.isIntegralNumber() && id.canConvertToLong() && known.remove(id.longValue())) selected.add(id.longValue());
        }
        return new ChatResult(200,last.status(),last.intent(),parameters,reply,last.data(),last.candidates(),
                List.copyOf(options),List.copyOf(results.subList(0,Math.max(0,results.size()-1))));
    }
    private static ObjectNode message(String role,String content) { return JSON.createObjectNode().put("role",role).put("content",content); }
    private static JsonNode parse(String text) {
        try {
            JsonNode obj = JSON.readTree(text.strip().replaceFirst("^```(?:json)?\\s*","").replaceFirst("\\s*```$",""));
            if (obj != null && obj.isObject()) return obj;
        } catch (JsonProcessingException ignored) { }
        throw invalid();
    }
    private static RestClientException invalid() { return new RestClientException("模型工具调用或回复格式异常"); }
}
