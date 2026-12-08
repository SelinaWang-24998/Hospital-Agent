package org.example.hospitalagent.controller;

import com.fasterxml.jackson.databind.JsonNode;
import org.example.hospitalagent.tool.HospitalReadTools;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.web.bind.annotation.*;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.web.server.ResponseStatusException;
import jakarta.servlet.http.HttpServletRequest;
import java.time.LocalDate;
import java.util.Map;

/** 为只读工具提供 REST 调试入口，后续 Tool Calling 可复用同一服务层。 */
@RestController
@RequestMapping("/api/agent/tools")
public class ReadToolController {
    private final HospitalReadTools tools;
    /** 注入只读工具服务。 */
    public ReadToolController(HospitalReadTools tools) { this.tools = tools; }

    /** 查询医院科室。 */
    @GetMapping(value = "/departments", produces = MediaType.APPLICATION_JSON_VALUE)
    public Map<String, Object> departments(@RequestHeader(value="Authorization", required=false) String auth) {
        return ok("query_departments", tools.departments(auth));
    }
    /** 查询指定科室的医生。 */
    @GetMapping(value = "/doctors", produces = MediaType.APPLICATION_JSON_VALUE)
    public Map<String, Object> doctors(@RequestParam Integer deptId,
            @RequestHeader(value="Authorization", required=false) String auth) {
        return ok("query_doctors", tools.doctors(deptId, auth));
    }
    /** 查询指定科室或医生的可预约排班。 */
    @GetMapping(value = "/schedules", produces = MediaType.APPLICATION_JSON_VALUE)
    public Map<String, Object> schedules(@RequestParam(required=false) Integer deptId,
            @RequestParam(required=false) Long doctorId,
            @RequestParam(required=false) @DateTimeFormat(iso=DateTimeFormat.ISO.DATE) LocalDate startDate,
            @RequestParam(required=false) @DateTimeFormat(iso=DateTimeFormat.ISO.DATE) LocalDate endDate,
            @RequestHeader(value="Authorization", required=false) String auth) {
        return ok("query_available_schedules", tools.schedules(deptId, doctorId, startDate, endDate, auth));
    }
    /** 查询当前患者预约，禁止通过参数伪造 patientId。 */
    @GetMapping(value = "/my-appointments", produces = MediaType.APPLICATION_JSON_VALUE)
    public Map<String, Object> appointments(@RequestHeader(value="Authorization", required=false) String auth,
            HttpServletRequest request) {
        if (!request.getParameterMap().isEmpty()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "本人预约查询不接受 patientId 等参数");
        }
        return ok("query_appointment_records", tools.appointments(auth));
    }
    /** 统一包装工具成功响应。 */
    private Map<String, Object> ok(String name, JsonNode data) {
        return Map.of("code", 200, "tool", name, "data", data);
    }
}
