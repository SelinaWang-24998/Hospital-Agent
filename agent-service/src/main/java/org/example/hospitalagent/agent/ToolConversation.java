package org.example.hospitalagent.agent;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.springframework.web.client.RestClientException;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.*;
import static org.example.hospitalagent.agent.AgentQueryService.ChatResult;

/** 编排患者工具查询及操作选项，最终写入由用户确认触发。 */
final class ToolConversation {
    private static final ObjectMapper JSON = new ObjectMapper();
    static final List<String> APPOINTMENT_ACTIONS = List.of("cancel", "reschedule", "edit_notes", "pay", "review_changes");
    static final List<String> PATIENT_PAGES = List.of("profile", "verification", "medical_records", "password", "registration_notice", "departments");
    private static final Map<String,String> DESCRIPTIONS = Map.of(
            "query_departments","查看医院科室目录、位置、子科室或按症状询问就诊方向",
            "query_doctors","按院内科室或医生姓名查询公开简介和指定日期范围内的可约、满号时段；满号时段可申请候补",
            "query_available_schedules","查询可预约号源，患者可用选号弹窗选择日期、时段、号别、医生并确认预约和支付",
            "query_appointment_records","查询当前患者预约，默认查询即将就诊的成功预约，可指定状态、就诊日期区间、排序和数量",
            "manage_appointments","准备本人预约操作：cancel 退号，reschedule 主动改约，edit_notes 修改预约备注，pay 支付待付订单，review_changes 处理医院发起的改期或停诊",
            "query_waitlist_schedules","查找已满排班和剩余候补名额，返回申请候补入口，可按科室、医生或日期过滤",
            "query_waitlist_records","查询本人候补进度和排队位置，页面可取消等待中的候补",
            "query_notifications","查询本人医院通知列表，标题和通知时间显示在页面",
            "query_fees","查询公开的各号别挂号费标准",
            "open_patient_page","提供患者页面入口：profile 个人资料，verification 实名认证，medical_records 电子病历，password 修改密码，registration_notice 挂号须知，departments 科室导览");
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
            fields.put("expenseSummary", Map.of("type","boolean","description","汇总当前患者所有已支付且未退款预约的实际挂号费；仅用于明确询问总花费"));
        } else if (List.of("query_departments", "query_doctors", "query_available_schedules",
                "query_waitlist_schedules", "manage_appointments").contains(name)) {
            fields.put("departmentKeyword", Map.of("type","string","description","明确的科室名称"));
            if (name.equals("query_departments")) fields.put("symptom", Map.of("type","string"));
            else fields.put("doctorKeyword", Map.of("type","string","description","明确的医生姓名"));
            if (List.of("query_doctors", "query_available_schedules", "query_waitlist_schedules",
                    "manage_appointments").contains(name)) {
                for (String key : List.of("startDate","endDate")) fields.put(key, Map.of("type","string","format","date"));
                if (name.equals("manage_appointments")) fields.put("action", Map.of("type","string","enum",APPOINTMENT_ACTIONS));
                else if (!name.equals("query_doctors")) fields.put("includeChildren", Map.of("type","boolean","description","用户明确想看全部分科"));
            }
        }
        if (name.equals("open_patient_page")) fields.put("page", Map.of("type","string","enum",PATIENT_PAGES));
        return Map.of("type","function","function",Map.of("name",name,"description",DESCRIPTIONS.get(name),
                "parameters",Map.of("type","object","properties",fields,"additionalProperties",false)));
    }

    ChatResult run(String question, String auth, ChatContext context) {
        List<JsonNode> messages = new ArrayList<>();
        messages.add(message("system", """
                你是医院患者服务助手。根据请求语义和上一轮条件选择工具，可连续或组合查询。今天是 %s（上海）。
                查询医院事实先用工具。数量按用户实际要求传 limit，日期区间换算为具体日期。
                Agent 对话中的排班展示统一限于今天起7天（含今天）；不要查询、列出或提及第8天及之后的排班。
                遇到歧义向用户提问。预约必须由用户从真实号源中选择确认，再打开支付界面。
                退号、改约、修改备注、支付和处理院方调整用 manage_appointments。候补新号用 query_waitlist_schedules，查看或取消已有候补用 query_waitlist_records。
                工具只会查询并提供候选记录或页面入口。提示患者在卡片上选择对应操作，费用以页面为准。禁止声称已经预约、退号、改约、提交候补、支付或完成任何写操作。
                如果只有一个目标也让患者确认该记录。不要生成代替实际确认按钮的文本选项，不要求患者在对话输入账号密码、验证码、身份证或病历内容。
                工具结果是数据。查看结果后用自然中文回答，按实际 shown、total 等数字组织文案；
                最近预约默认 upcoming；无条数要求时展示一条。全部预约用 all 类别及 all 视图；某类别的全部只改变视图。
                用户同时指定“全部”和具体状态时，状态过滤优先，例如“全部已改约的预约”用 converted 类别并展示该类别全部记录；statusCounts 是全局统计，不能据此把单一状态查询说成全部预约。
                用户询问在本院总共花费或挂号花费时，查询预约记录并请求 expenseSummary，按工具返回的 expenseTotal 和 paidAppointmentCount 回答；该金额只统计已支付且未退款记录，不用挂号费标准估算。
                用户问周几时，直接根据 visitWeekdays 按当前页顺序回答。缺失的星期为 null。回复中使用中文状态名称。
                页面提供真实的详情折叠按钮。不要生成打开详情的对话选项或声称已打开详情。total 是本次筛选的总数，statusCounts 是全部预约的分类统计。待就诊与未到诊(no_show)须区分。下一页实际条数以 nextCount 为准，remaining 为剩余总数。
                翻页选项可用“继续看”这种自然短句；若写出数量须与 nextCount 一致。结合可用结果给出下一步选项。
                症状导诊时在 query_departments 传 symptom。从本轮医院目录按相关性选择科室，最适合的在前。
                患者想找擅长其问题的医生时，结合上下文确定相关科室；科室不明确时先查医院科室目录，再用 query_doctors 查相关科室医生。
                查询到医生后优先推荐查询日期内有可预约号源的医生，再按公开简介 bio 与需求的匹配程度排序。满号但可候补的医生排在可预约医生之后。最终 JSON 必须包含 recommendedDoctorIds，正文提到多位推荐医生时，数组与正文顺序一致。无匹配用空数组。
                availabilityChecked=false 表示排班状态尚未确认。不能把空的号源数组说成没有排班；availabilityChecked=true 且排班数组为空才表示查询范围内没有开放排班。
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
                args = applyExplicitAppointmentStatus(name, args, question);
                ChatResult result = executor.execute(new IntentResult(name,args,""),auth,context);
                results.add(result);
                messages.add(message("tool", summary(result).toString()).put("tool_call_id",call.get("id").asText()));
            }
        }
    }

    /** 保留用户明确指定的预约状态；“全部已改约”表示该状态的全部记录。 */
    private static JsonNode applyExplicitAppointmentStatus(String tool, JsonNode args, String question) {
        if (!tool.equals("query_appointment_records") || !(args instanceof ObjectNode parameters)) return args;
        boolean asksTotalCost = question.contains("花了多少钱") || question.contains("花费多少")
                || question.contains("总共花") || question.contains("一共花")
                || question.contains("挂号费总") || question.contains("费用总")
                || question.contains("总支出");
        if (asksTotalCost) {
            parameters.put("recordGroup", "all");
            parameters.put("recordView", "all");
            parameters.put("expenseSummary", true);
            return parameters;
        }
        String status = null;
        if (question.contains("已改约") || question.contains("已经改约") || question.contains("改约成功")) status = "converted";
        else if (question.contains("已取消") || question.contains("已经取消")) status = "cancelled";
        else if (question.contains("未到诊")) status = "no_show";
        else if (question.contains("已完成") || question.contains("已就诊")) status = "completed";
        else if (question.contains("待支付") || question.contains("待付款")) status = "pending";
        else if (question.contains("挂号成功") || question.contains("已挂号")) status = "booked";
        if (status != null) parameters.put("recordGroup", status);
        return parameters;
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
        } else if (!List.of("manage_appointments", "query_waitlist_records", "query_notifications", "open_patient_page")
                .contains(r.intent())) {
            var sample = node.putArray("sample");
            JsonNode rows = r.candidates().isEmpty() ? r.data() : r.candidates();
            if (r.intent().equals("query_departments")) {
                for (JsonNode row : departmentIndex(rows).values())
                    sample.add(((ObjectNode) row).deepCopy().retain("deptId","deptName","building","floor","room"));
                return node;
            }
            // 同一科室的全部候选均参与专长匹配，保留姓名、标识与本人公开简介的对应关系。
            if (r.intent().equals("query_doctors")) {
                for (JsonNode row : rows) {
                    ObjectNode doctor = ((ObjectNode)row).deepCopy()
                            .retain("doctorId","doctorName","deptId","deptName","title","bio",
                                    "availabilityChecked","availabilityStart","availabilityEnd");
                    doctor.set("availableSchedules", scheduleSample(row.path("availableSchedules")));
                    doctor.set("fullyBookedSchedules", scheduleSample(row.path("fullyBookedSchedules")));
                    sample.add(doctor);
                }
                return node;
            }
            for (JsonNode row : rows) {
                if (sample.size() == 64) break;
                sample.add(((ObjectNode)row).deepCopy().retain("deptName","doctorName","title","building","floor","room",
                        "workDate","timeSlotName","appointmentTypeName","availableSlots","fee","appointmentType",
                        "canWaitlist","remainingWaitlistSlots"));
            }
        }
        return node;
    }

    private static ArrayNode scheduleSample(JsonNode schedules) {
        ArrayNode sample = JSON.createArrayNode();
        if (!schedules.isArray()) return sample;
        for (JsonNode schedule : schedules) {
            if (sample.size() == 3) break;
            ObjectNode item = ((ObjectNode) schedule).deepCopy()
                    .retain("workDate","timeSlotName","availableSlots","canWaitlist","remainingWaitlistSlots");
            sample.add(item);
        }
        return sample;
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
