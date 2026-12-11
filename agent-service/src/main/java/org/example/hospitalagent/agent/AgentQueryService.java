package org.example.hospitalagent.agent;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.example.hospitalagent.tool.HospitalReadTools;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeParseException;
import java.math.BigDecimal;
import java.util.*;

/** 根据模型意图查询医院数据，生成患者可以选择的业务记录。 */
@Service
public class AgentQueryService {
    private final DeepSeekClient model;
    private final HospitalReadTools tools;

    public AgentQueryService(DeepSeekClient model, HospitalReadTools tools) {
        this.model = model;
        this.tools = tools;
    }

    /** 使用上一轮条件理解追问，所有医院查询仍使用本次请求的凭证。 */
    public ChatResult query(String message, String authorization, ChatContext context) {
        return new ToolConversation(model, this).run(message, authorization, context);
    }

    ChatResult execute(IntentResult intent, String authorization, ChatContext context) {
        ObjectNode parameters = JsonNodeFactory.instance.objectNode();
        String kind = intent.intent();
        if (kind.equals("unknown")) return clarify(kind, parameters, intent.reply(), List.of());
        if (kind.equals("query_appointment_records")) {
            return appointmentPage(intent, context, authorization);
        }
        switch (kind) {
            case "manage_appointments":
                return appointmentActions(intent, parameters, authorization);
            case "query_waitlist_records":
                return completed(kind, parameters, tools.waitlist(authorization), "候补记录");
            case "query_notifications":
                return completed(kind, parameters, tools.notifications(authorization), "本人通知");
            case "query_fees":
                return completed(kind, parameters, tools.fees(authorization), "挂号费标准");
            case "open_patient_page":
                String page = text(intent.parameters(), "page", parameters);
                if (page == null || !ToolConversation.PATIENT_PAGES.contains(page)) {
                    return clarify(kind, parameters.removeAll(), "请说明需要打开的患者服务。", List.of());
                }
                return new ChatResult(200, "completed", kind, parameters, "已提供相关页面入口。", array(List.of()), array(List.of()));
            default:
                break;
        }
        boolean waitlist = kind.equals("query_waitlist_schedules");
        boolean isSchedule = waitlist || kind.equals("query_available_schedules");
        boolean checkDoctorAvailability = kind.equals("query_doctors") || isSchedule;
        if (!isSchedule && !Set.of("query_departments", "query_doctors").contains(kind)) {
            return clarify("unknown", parameters, "请说明要查询的科室、医生、号源或本人预约记录。", List.of());
        }

        String department = text(intent.parameters(), "departmentKeyword", parameters);
        String doctor = text(intent.parameters(), "doctorKeyword", parameters);
        String symptom = text(intent.parameters(), "symptom", parameters);
        LocalDate start = null;
        LocalDate end = null;
        if (checkDoctorAvailability) {
            LocalDate today = LocalDate.now(ZoneId.of("Asia/Shanghai"));
            try {
                String from = text(intent.parameters(), "startDate", parameters);
                String to = text(intent.parameters(), "endDate", parameters);
                LocalDate requestedStart = from == null ? today : LocalDate.parse(from);
                LocalDate requestedEnd = to == null ? requestedStart.plusDays(6) : LocalDate.parse(to);
                LocalDate latest = today.plusDays(6);
                if (requestedEnd.isBefore(requestedStart) || requestedEnd.isBefore(today)
                        || requestedStart.isAfter(latest)) {
                    return clarify(kind, parameters, "请提供今天起30天内的查询日期，结束日期不能早于开始日期。", List.of());
                }
                start = requestedStart.isBefore(today) ? today : requestedStart;
                end = requestedEnd.isAfter(latest) ? latest : requestedEnd;
            } catch (DateTimeParseException ex) {
                return clarify(kind, parameters, "请明确查询日期，例如“明天”或 YYYY-MM-DD。", List.of());
            }
            parameters.put("startDate", start.toString()).put("endDate", end.toString());
        }

        List<JsonNode> departmentScope = new ArrayList<>();
        if (department != null || kind.equals("query_departments")) {
            JsonNode tree = tools.departments(authorization);
            List<JsonNode> catalog = flatten(tree);
            if (department == null) {
                if (symptom != null) {
                    return clarify(kind, parameters, "已获取本院导诊候选科室，请结合用户描述选择相关科室并排序。", catalog);
                }
                return completed(kind, parameters, tree, "科室（包含下属科室）");
            }
            List<JsonNode> matches = match(catalog, "deptName", department);
            if (matches.size() != 1) {
                return clarify(kind, parameters, matches.isEmpty() ? "未找到该科室，请提供本院科室名称。"
                        : "匹配到多个科室，请提供更完整的科室名称。", matches);
            }
            JsonNode selected = matches.get(0);
            parameters.put("deptId", id(selected, "deptId").intValue());
            parameters.put("departmentKeyword", selected.path("deptName").asText());
            if (kind.equals("query_departments")) return completed(kind, parameters, array(List.of(selected)), "科室（包含下属科室）");
            if (isSchedule && doctor == null && selected.path("children").size() > 0
                    && !intent.parameters().path("includeChildren").asBoolean(false)) {
                List<JsonNode> children = new ArrayList<>();
                parameters.put("chooseSubdepartment", true);
                selected.path("children").forEach(children::add);
                return clarify(kind, parameters, "您想挂" + selected.path("deptName").asText()
                        + "的哪个分科？可以选择下方科室，也可以回复“全部分科”。", children);
            }
            departmentScope = flatten(array(List.of(selected)));
        }

        if (department == null && doctor == null) {
            if (waitlist) {
                return completed(kind, parameters, tools.waitlistSchedules(null, null, start, end, authorization), "已满排班");
            }
            return clarify(kind, parameters, "请提供要查询的科室名称或医生姓名。", List.of());
        }
        Long doctorId = null;
        if (kind.equals("query_doctors") || doctor != null) {
            Set<Long> deptIds = new HashSet<>();
            for (JsonNode item : departmentScope) deptIds.add(id(item, "deptId"));
            List<JsonNode> doctors = new ArrayList<>();
            for (JsonNode item : tools.doctorDirectory(authorization)) {
                if (department == null || deptIds.contains(id(item, "deptId"))) doctors.add(item);
            }
            if (doctor != null) {
                doctors = match(doctors, "doctorName", doctor);
                if (doctors.size() != 1) {
                    return clarify(kind, parameters, doctors.isEmpty() ? "未找到符合条件的医生，请核对姓名和科室。"
                            : "匹配到多位医生，请同时提供科室和完整姓名。", doctors);
                }
                doctorId = id(doctors.get(0), "doctorId");
                parameters.put("doctorId", doctorId).put("doctorKeyword", doctors.get(0).path("doctorName").asText());
            }
            if (kind.equals("query_doctors")) {
                return completed(kind, parameters,
                        doctorsWithAvailability(doctors, start, end, authorization), "医生");
            }
        }

        ArrayNode schedules = JsonNodeFactory.instance.arrayNode();
        if (doctorId != null) {
            schedules.addAll((ArrayNode) findSchedules(waitlist, null, doctorId, start, end, authorization));
        } else {
            // 医院只按精确 deptId 查询；父科室须包含全部后代，任一请求失败则整体失败。
            Set<Long> visited = new HashSet<>();
            Set<Long> scheduleIds = new HashSet<>();
            ArrayNode resolvedIds = parameters.putArray("deptIds");
            for (JsonNode item : departmentScope) {
                long deptId = id(item, "deptId");
                if (!visited.add(deptId)) continue;
                resolvedIds.add(deptId);
                for (JsonNode schedule : findSchedules(waitlist, (int) deptId, null, start, end, authorization)) {
                    if (scheduleIds.add(id(schedule, "scheduleId"))) schedules.add(schedule);
                }
            }
        }
        return completed(kind, parameters, schedules, waitlist ? "已满排班" : "可预约排班");
    }

    private JsonNode findSchedules(boolean waitlist, Integer deptId, Long doctorId, LocalDate start, LocalDate end, String auth) {
        return waitlist ? tools.waitlistSchedules(deptId, doctorId, start, end, auth)
                : tools.schedules(deptId, doctorId, start, end, auth);
    }

    /** 为医生目录按统一日期范围附加可预约和满号候补时段。 */
    private ArrayNode doctorsWithAvailability(List<JsonNode> doctors, LocalDate start, LocalDate end, String auth) {
        Map<Long, List<JsonNode>> availableByDoctor = new HashMap<>();
        Map<Long, List<JsonNode>> fullByDoctor = new HashMap<>();
        Map<Long, JsonNode> waitlistBySchedule = new HashMap<>();
        Set<Long> departmentIds = new LinkedHashSet<>();
        for (JsonNode doctor : doctors) departmentIds.add(id(doctor, "deptId"));

        for (long departmentId : departmentIds) {
            for (JsonNode schedule : tools.allSchedules((int) departmentId, null, start, end, auth)) {
                String status = schedule.path("status").asText();
                if (!status.equalsIgnoreCase("open") && !status.equalsIgnoreCase("full")) continue;
                Map<Long, List<JsonNode>> target = schedule.path("availableSlots").asInt() > 0
                        ? availableByDoctor : fullByDoctor;
                target.computeIfAbsent(id(schedule, "doctorId"), ignored -> new ArrayList<>()).add(schedule);
            }
            if (bearer(auth)) {
                for (JsonNode schedule : tools.waitlistSchedules((int) departmentId, null, start, end, auth)) {
                    waitlistBySchedule.put(id(schedule, "scheduleId"), schedule);
                }
            }
        }

        ArrayNode result = JsonNodeFactory.instance.arrayNode();
        for (JsonNode doctor : doctors) {
            long doctorId = id(doctor, "doctorId");
            ObjectNode item = doctor.deepCopy();
            item.set("availableSchedules", array(availableByDoctor.getOrDefault(doctorId, List.of())));
            ArrayNode fullSchedules = item.putArray("fullyBookedSchedules");
            for (JsonNode schedule : fullByDoctor.getOrDefault(doctorId, List.of())) {
                ObjectNode full = schedule.deepCopy();
                JsonNode waitlist = waitlistBySchedule.get(id(schedule, "scheduleId"));
                if (waitlist != null && waitlist.isObject()) full.setAll((ObjectNode) waitlist);
                fullSchedules.add(full);
            }
            item.put("availabilityChecked", true);
            item.put("waitlistChecked", bearer(auth));
            item.put("availabilityStart", start.toString());
            item.put("availabilityEnd", end.toString());
            result.add(item);
        }
        return result;
    }

    private boolean bearer(String auth) {
        return auth != null && auth.startsWith("Bearer ") && !auth.substring(7).isBlank();
    }

    /** 从患者本人的预约中筛选候选项，动作与具体记录由患者在页面选择。 */
    private ChatResult appointmentActions(IntentResult intent, ObjectNode parameters, String auth) {
        String action = text(intent.parameters(), "action", parameters);
        if (action == null || !ToolConversation.APPOINTMENT_ACTIONS.contains(action)) {
            return clarify(intent.intent(), parameters, "请说明要对预约执行的操作。", List.of());
        }
        Set<String> statuses = switch (action) {
            case "cancel", "reschedule", "edit_notes" -> Set.of("pending", "booked");
            case "pay" -> Set.of("pending");
            default -> Set.of("pending_patient_confirm", "waiting_patient_action");
        };
        var dateFilter = AppointmentFilter.from(intent.parameters(), null, "all");
        String doctor = text(intent.parameters(), "doctorKeyword", parameters);
        String department = text(intent.parameters(), "departmentKeyword", parameters);
        LocalDate today = LocalDate.now(ZoneId.of("Asia/Shanghai"));
        var records = dateFilter.select(tools.appointments(auth), today).stream()
                .filter(row -> statuses.contains(row.path("status").asText()))
                .filter(row -> doctor == null || row.path("doctorName").asText().contains(doctor))
                .filter(row -> department == null || row.path("deptName").asText().contains(department))
                .toList();
        return completed(intent.intent(), parameters, array(records), "可处理的预约");
    }

    /** 在本人预约中先筛选并按所选时序排列，再应用游标与数量。 */
    private ChatResult appointmentPage(IntentResult intent, ChatContext context, String auth) {
        JsonNode all = tools.appointments(auth);
        String view = intent.parameters().path("recordView").asText("recent");
        boolean next = "next".equals(view) && context != null && intent.intent().equals(context.intent());
        AppointmentFilter filter = AppointmentFilter.from(intent.parameters(), next ? context : null, view);
        List<JsonNode> records = filter.select(all, LocalDate.now(ZoneId.of("Asia/Shanghai")));
        int total = records.size();
        ObjectNode page = JsonNodeFactory.instance.objectNode().put("total", total);
        filter.describe(page, all);
        if (intent.parameters().path("expenseSummary").asBoolean(false)) {
            BigDecimal expenseTotal = BigDecimal.ZERO;
            int paidCount = 0;
            int missingAmountCount = 0;
            for (JsonNode record : all) {
                if (!record.path("paymentStatus").asText().equals("paid")) continue;
                JsonNode amount = record.path("feeFinal");
                if (!amount.isNumber()) {
                    missingAmountCount++;
                    continue;
                }
                expenseTotal = expenseTotal.add(amount.decimalValue());
                paidCount++;
            }
            page.put("expenseTotal", expenseTotal.setScale(2, java.math.RoundingMode.HALF_UP).toPlainString())
                    .put("paidAppointmentCount", paidCount)
                    .put("missingAmountCount", missingAmountCount)
                    .put("expenseBasis", "paymentStatus=paid 的预约 feeFinal 合计；未支付和已退款记录不计入");
            String reply = "已按本人预约的实际支付记录汇总，已支付且未退款的挂号费合计 "
                    + expenseTotal.setScale(2, java.math.RoundingMode.HALF_UP).toPlainString() + " 元，共 " + paidCount + " 笔。";
            if (missingAmountCount > 0) reply += "另有 " + missingAmountCount + " 笔已支付记录缺少费用，未计入合计。";
            return new ChatResult(200, "completed", intent.intent(), page, reply, array(List.of()), array(List.of()));
        }
        int start = 0;
        if (next && filter.matches(context) && context.afterAppointmentId() != null) {
            for (int i = 0; i < total; i++) {
                if (records.get(i).path("appointmentId").asLong() == context.afterAppointmentId()) {
                    start = i + 1;
                    break;
                }
            }
        }
        JsonNode requested = intent.parameters().get("limit");
        int limit = next && context.limit() != null ? context.limit() : 1;
        if (requested != null) {
            if (!requested.isIntegralNumber() || !requested.canConvertToInt() || requested.intValue() < 1)
                throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "预约记录数量必须为正整数");
            limit = requested.intValue();
        }
        int end = "all".equals(view) ? total : start + Math.min(total - start, limit);
        page.put("limit", limit).put("shown", end - start).put("remaining", total - end)
                .put("nextCount", Math.min(limit, total - end));
        boolean more = end < total;
        page.put("hasMore", more);
        if (end > 0) page.set("afterAppointmentId", records.get(end - 1).path("appointmentId"));
        String reply = "本次条件下共有 " + total + " 条预约记录。";
        if (start < end) reply += "本次展示第 " + (start + 1) + " 至 " + end + " 条。";
        if (start == total && total > 0) reply += "您已经看完了。";
        return new ChatResult(200, "completed", intent.intent(), page, reply,
                array(records.subList(start, end)), array(List.of()));
    }

    /** 参数仅接受字符串，不使用模型生成的 ID、URL、身份或工具名。 */
    private String text(JsonNode source, String field, ObjectNode target) {
        JsonNode value = source.get(field);
        if (value == null || value.isNull()) return null;
        if (!value.isTextual()) throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "模型返回的查询参数格式异常");
        String result = value.asText().strip();
        if (result.isEmpty()) return null;
        target.put(field, result);
        return result;
    }

    /** 实体名称先精确匹配，再返回包含该名称的候选；不在本地判断用户意图。 */
    private List<JsonNode> match(List<JsonNode> items, String field, String keyword) {
        List<JsonNode> exact = items.stream().filter(n -> n.path(field).asText().equals(keyword)).toList();
        return exact.isEmpty() ? items.stream().filter(n -> n.path(field).asText().contains(keyword)).toList() : exact;
    }

    private List<JsonNode> flatten(JsonNode tree) {
        List<JsonNode> result = new ArrayList<>();
        for (JsonNode item : tree) {
            result.add(item);
            result.addAll(flatten(item.path("children")));
        }
        return result;
    }

    /** 医院目录也需要校验，不能将缺失或溢出的 ID 转为 0 后查询。 */
    private Long id(JsonNode item, String field) {
        JsonNode value = item.path(field);
        if (!value.isIntegralNumber() || !value.canConvertToLong() || value.longValue() <= 0
                || (field.equals("deptId") && !value.canConvertToInt())) {
            throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "医院接口返回的标识格式异常");
        }
        return value.longValue();
    }

    private ArrayNode array(List<JsonNode> items) {
        ArrayNode result = JsonNodeFactory.instance.arrayNode();
        items.forEach(result::add);
        return result;
    }

    private ChatResult completed(String intent, ObjectNode parameters, JsonNode data, String label) {
        String reply = data.isEmpty() ? "未查询到符合条件的" + label + "。" : "查询到 " + data.size() + " 条" + label + "，详情见 data。";
        return new ChatResult(200, "completed", intent, parameters, reply, data, array(List.of()));
    }

    private ChatResult clarify(String intent, ObjectNode parameters, String reply, List<JsonNode> candidates) {
        return new ChatResult(200, "needs_clarification", intent, parameters, reply, array(List.of()), array(candidates));
    }

    /** data 仅存已完成查询的数据；候选项和追问单独返回。 */
    public record ChatResult(int code, String status, String intent, JsonNode parameters,
                             String reply, JsonNode data, JsonNode candidates, List<String> options,
                             List<ChatResult> related) {
        ChatResult(int code, String status, String intent, JsonNode parameters, String reply, JsonNode data, JsonNode candidates) {
            this(code, status, intent, parameters, reply, data, candidates, List.of(), List.of());
        }
    }
}
