package org.example.hospitalagent.tool;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.example.hospitalagent.client.HospitalApiClient;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.http.HttpStatus;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.LinkedHashMap;
import java.util.Map;

/** 医院只读工具：校验参数、调用医院 API，并过滤返回字段。 */
@Service
public class HospitalReadTools {
    private final HospitalApiClient client;
    /** 注入医院 API 客户端。 */
    public HospitalReadTools(HospitalApiClient client) { this.client = client; }

    /** 查询科室树，只返回 Agent 需要的字段。 */
    public JsonNode departments(String authorization) {
        ArrayNode result = JsonNodeFactory.instance.arrayNode();
        for (JsonNode item : data("/api/departments/all", Map.of(), authorization)) {
            result.add(department(item));
        }
        return result;
    }

    /** 递归整理科室及其子科室。 */
    private ObjectNode department(JsonNode item) {
        ObjectNode result = select(item, "deptId", "parentDeptId", "deptName", "building", "floor", "room");
        ArrayNode children = result.putArray("children");
        if (item.path("children").isArray()) {
            item.path("children").forEach(child -> children.add(department(child)));
        }
        return result;
    }

    /** 按科室查询医生并过滤医生信息。 */
    public JsonNode doctors(Integer deptId, String authorization) {
        positive(deptId, "deptId");
        return project(data("/api/doctor/dept/" + deptId, Map.of(), authorization),
                "doctorId", "deptId", "doctorName", "deptName", "title", "bio");
    }

    /** 查询医生目录用于真实姓名解析；不向 Agent 暴露联系方式。 */
    public JsonNode doctorDirectory(String authorization) {
        return project(data("/api/doctor/list", Map.of(), authorization),
                "doctorId", "deptId", "doctorName", "deptName", "title", "bio");
    }

    /** 查询指定日期范围内可预约的排班和号源。 */
    public JsonNode schedules(Integer deptId, Long doctorId, LocalDate start, LocalDate end, String authorization) {
        if (deptId == null && doctorId == null) bad("请提供 deptId 或 doctorId");
        return project(data("/api/patient/schedules/available", scheduleParams(deptId, doctorId, start, end), authorization),
                "scheduleId", "doctorId", "doctorName", "doctorTitle", "deptId", "deptName",
                "roomId", "roomName", "workDate", "timeSlot", "timeSlotName", "appointmentTypeId",
                "appointmentTypeName", "availableSlots", "status", "fee");
    }

    /** 查询医生目录展示用的全部排班；调用方只把仍开放的排班归入预约状态。 */
    public JsonNode allSchedules(Integer deptId, Long doctorId, LocalDate start, LocalDate end, String authorization) {
        if (deptId == null && doctorId == null) bad("请提供 deptId 或 doctorId");
        return project(data("/api/patient/schedules/all", scheduleParams(deptId, doctorId, start, end), authorization),
                "scheduleId", "doctorId", "doctorName", "doctorTitle", "deptId", "deptName",
                "roomId", "roomName", "workDate", "timeSlot", "timeSlotName", "appointmentTypeId",
                "appointmentTypeName", "availableSlots", "status", "fee");
    }

    /** 查询已满排班和剩余候补名额，供患者选择候补。 */
    public JsonNode waitlistSchedules(Integer deptId, Long doctorId, LocalDate start, LocalDate end, String auth) {
        requirePatientToken(auth);
        return project(data("/api/waitlist/fully-booked-schedules", scheduleParams(deptId, doctorId, start, end), auth),
                "scheduleId", "doctorId", "doctorName", "doctorTitle", "deptId", "deptName", "workDate",
                "timeSlot", "timeSlotName", "totalWaiting", "canWaitlist", "remainingWaitlistSlots");
    }

    private Map<String, Object> scheduleParams(Integer deptId, Long doctorId, LocalDate start, LocalDate end) {
        if (deptId != null) positive(deptId, "deptId");
        if (doctorId != null) positive(doctorId, "doctorId");
        LocalDate today = LocalDate.now(ZoneId.of("Asia/Shanghai"));
        if (start == null) start = today;
        if (end == null) end = start.plusDays(6);
        if (start.isBefore(today) || end.isBefore(start) || end.isAfter(today.plusDays(29))) {
            bad("日期必须在今天起的30天内，且结束日期不得早于开始日期");
        }
        Map<String, Object> params = new LinkedHashMap<>();
        if (deptId != null) params.put("deptId", deptId);
        if (doctorId != null) params.put("doctorId", doctorId);
        params.put("startDate", start);
        params.put("endDate", end);
        return params;
    }

    /** 查询当前 JWT 对应患者的预约记录。 */
    public JsonNode appointments(String authorization) {
        requirePatientToken(authorization);
        // Identity and ownership are verified by the hospital API; no patientId argument exists.
        return project(data("/api/patient/appointment/list", Map.of(), authorization),
                "appointmentId", "doctorName", "doctorTitle", "deptName", "building", "roomName",
                "typeName", "appointmentTime", "bookingTime", "status", "paymentStatus", "feeOriginal", "feeFinal",
                "sourceAppointmentTime", "sourceDoctorName");
    }

    /** 查询本人的候补记录及实时排队位置。 */
    public JsonNode waitlist(String auth) {
        requirePatientToken(auth);
        return project(data("/api/waitlist/my-detail", Map.of(), auth), "waitId", "doctorName", "doctorTitle",
                "deptName", "workDate", "timeSlotName", "appointmentTypeName", "status", "queuePosition",
                "totalWaiting", "convertedAppointmentId");
    }

    /** 查询本人通知摘要，邮件地址和正文留在原系统。 */
    public JsonNode notifications(String auth) {
        requirePatientToken(auth);
        return project(data("/api/notifications/my", Map.of(), auth), "subject", "status", "sentAt", "createdAt");
    }

    /** 查询医院公开的挂号费标准。 */
    public JsonNode fees(String auth) {
        return project(data("/api/fee/type_amount", Map.of(), auth), "appointmentType", "fee");
    }

    private void requirePatientToken(String authorization) {
        if (authorization == null || !authorization.startsWith("Bearer ") || authorization.substring(7).isBlank()) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "请以患者身份登录");
        }
    }

    /** 调用医院接口并统一校验响应状态和数据结构。 */
    private JsonNode data(String path, Map<String, ?> params, String authorization) {
        JsonNode body = client.get(path, params, authorization);
        if (body == null || !body.path("code").isIntegralNumber()) {
            throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "医院接口返回格式异常");
        }
        int code = body.path("code").asInt();
        if (code != 200) {
            HttpStatus status = code == 401 ? HttpStatus.UNAUTHORIZED : code == 403 ? HttpStatus.FORBIDDEN
                    : code == 400 ? HttpStatus.BAD_REQUEST : HttpStatus.BAD_GATEWAY;
            throw new ResponseStatusException(status, "医院接口拒绝本次查询，请检查登录状态和查询条件");
        }
        if (!body.path("data").isArray()) {
            throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "医院接口未返回预期列表");
        }
        return body.get("data");
    }

    /** 对列表结果应用字段白名单。 */
    private ArrayNode project(JsonNode items, String... fields) {
        ArrayNode result = JsonNodeFactory.instance.arrayNode();
        items.forEach(item -> result.add(select(item, fields)));
        return result;
    }
    /** 从单个 JSON 对象中选择指定字段。 */
    private ObjectNode select(JsonNode item, String... fields) {
        ObjectNode result = JsonNodeFactory.instance.objectNode();
        for (String field : fields) if (item.has(field)) result.set(field, item.get(field));
        return result;
    }
    /** 校验 ID 参数必须为正数。 */
    private void positive(Number value, String name) {
        if (value == null || value.longValue() <= 0) bad(name + " 必须为正整数");
    }
    /** 抛出统一的请求参数错误。 */
    private void bad(String message) { throw new ResponseStatusException(HttpStatus.BAD_REQUEST, message); }
}
