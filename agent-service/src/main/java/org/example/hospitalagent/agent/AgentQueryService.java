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
import java.util.*;

/** LLM 负责理解，服务端只从真实目录解析实体并执行白名单只读工具。 */
@Service
public class AgentQueryService {
    private final DeepSeekClient model;
    private final HospitalReadTools tools;

    public AgentQueryService(DeepSeekClient model, HospitalReadTools tools) {
        this.model = model;
        this.tools = tools;
    }

    /** 无会话状态；所有身份来自本次 HTTP 请求，模型提供的 ID 和凭证一律不用。 */
    public ChatResult query(String message, String authorization) {
        IntentResult intent = model.analyze(message);
        ObjectNode parameters = JsonNodeFactory.instance.objectNode();
        String kind = intent.intent();
        if (kind.equals("unknown")) return clarify(kind, parameters, intent.reply(), List.of());
        if (kind.equals("query_appointment_records")) {
            return completed(kind, parameters, tools.appointments(authorization), "预约记录");
        }
        if (!Set.of("query_departments", "query_doctors", "query_available_schedules").contains(kind)) {
            return clarify("unknown", parameters, "请说明要查询的科室、医生、号源或本人预约记录。", List.of());
        }

        String department = text(intent.parameters(), "departmentKeyword", parameters);
        String doctor = text(intent.parameters(), "doctorKeyword", parameters);
        String symptom = text(intent.parameters(), "symptom", parameters);
        LocalDate start = null;
        LocalDate end = null;
        if (kind.equals("query_available_schedules")) {
            LocalDate today = LocalDate.now(ZoneId.of("Asia/Shanghai"));
            try {
                String from = text(intent.parameters(), "startDate", parameters);
                String to = text(intent.parameters(), "endDate", parameters);
                LocalDate requestedStart = from == null ? today : LocalDate.parse(from);
                LocalDate requestedEnd = to == null ? requestedStart.plusDays(6) : LocalDate.parse(to);
                LocalDate latest = today.plusDays(29);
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
                    return clarify(kind, parameters, "已获取本院科室。当前查询工具不能仅凭症状确定就诊科室，请咨询导诊后提供科室名称。", catalog);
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
            departmentScope = flatten(array(List.of(selected)));
        }

        if (department == null && doctor == null) {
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
            if (kind.equals("query_doctors")) return completed(kind, parameters, array(doctors), "医生");
        }

        ArrayNode schedules = JsonNodeFactory.instance.arrayNode();
        if (doctorId != null) {
            schedules.addAll((ArrayNode) tools.schedules(null, doctorId, start, end, authorization));
        } else {
            // 医院只按精确 deptId 查询；父科室须包含全部后代，任一请求失败则整体失败。
            Set<Long> visited = new HashSet<>();
            Set<Long> scheduleIds = new HashSet<>();
            ArrayNode resolvedIds = parameters.putArray("deptIds");
            for (JsonNode item : departmentScope) {
                long deptId = id(item, "deptId");
                if (!visited.add(deptId)) continue;
                resolvedIds.add(deptId);
                for (JsonNode schedule : tools.schedules((int) deptId, null, start, end, authorization)) {
                    if (scheduleIds.add(id(schedule, "scheduleId"))) schedules.add(schedule);
                }
            }
        }
        return completed(kind, parameters, schedules, "可预约排班");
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
                             String reply, JsonNode data, JsonNode candidates) {}
}
