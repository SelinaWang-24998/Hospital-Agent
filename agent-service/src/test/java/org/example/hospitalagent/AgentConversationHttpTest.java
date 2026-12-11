package org.example.hospitalagent;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.example.hospitalagent.agent.AgentQueryService;
import org.example.hospitalagent.agent.AgentHistory;
import org.example.hospitalagent.agent.DeepSeekClient;
import org.example.hospitalagent.client.HospitalApiClient;
import org.example.hospitalagent.config.AgentProperties;
import org.example.hospitalagent.controller.AgentController;
import org.example.hospitalagent.controller.AgentExceptionHandler;
import org.example.hospitalagent.controller.PatientActionConfirmations;
import org.example.hospitalagent.tool.HospitalReadTools;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.client.RestClient;

import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.ZoneId;

import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.response.MockRestResponseCreators.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/** 模拟模型和医院 HTTP 边界，验证完整只读编排及权限隔离。 */
class AgentConversationHttpTest {
    private static final String TREE = """
            [{"deptId":10,"deptName":"内科","children":[
              {"deptId":11,"deptName":"呼吸内科"},{"deptId":12,"deptName":"神经内科"}]}]
            """;
    private static final String DOCTORS = """
            [{"doctorId":31,"deptId":11,"doctorName":"王明","phone":"private","email":"private"},
             {"doctorId":32,"deptId":12,"doctorName":"王明"},
             {"doctorId":33,"deptId":20,"doctorName":"李华"}]
            """;
    private final ObjectMapper mapper = new ObjectMapper();
    private MockRestServiceServer model;
    private MockRestServiceServer hospital;
    private MockRestServiceServer history;
    private boolean recordedHistory;
    private MockMvc mvc;
    private com.fasterxml.jackson.databind.JsonNode rankedIds;
    private com.fasterxml.jackson.databind.JsonNode toolPayload;
    private boolean omitInitialDoctorOrder;

    @BeforeEach void setup() {
        var modelBuilder = RestClient.builder();
        model = MockRestServiceServer.bindTo(modelBuilder).ignoreExpectOrder(true).build();
        model.expect(org.springframework.test.web.client.ExpectedCount.between(0,100),
                        org.springframework.test.web.client.match.MockRestRequestMatchers.jsonPath("$.messages[2].role").value("assistant"))
                .andRespond(request -> {
                    var outgoing = (org.springframework.mock.http.client.MockClientHttpRequest) request;
                    toolPayload = mapper.readTree(mapper.readTree(outgoing.getBodyAsBytes()).at("/messages/3/content").asText());
                    var answer = mapper.createObjectNode().put("reply","根据查询结果展示。");
                    answer.putArray("options").add("继续看");
                    if (rankedIds != null) answer.set("recommendedDeptIds", rankedIds);
                    if (!omitInitialDoctorOrder) answer.put("doctorView","directory");
                    else if (mapper.readTree(outgoing.getBodyAsBytes()).path("messages").size() > 4)
                        answer.putArray("recommendedDoctorIds").add(32).add(31);
                    var body = mapper.createObjectNode();
                    body.putArray("choices").addObject().putObject("message").put("content",answer.toString());
                    return withSuccess(body.toString(), MediaType.APPLICATION_JSON).createResponse(request);
                });
        var hospitalBuilder = RestClient.builder().baseUrl("https://hospital.test");
        hospital = MockRestServiceServer.bindTo(hospitalBuilder).build();
        var properties = new AgentProperties();
        properties.setDeepseekApiUrl("https://model.test/chat");
        properties.setDeepseekApiKey("model-test");
        var client = new HospitalApiClient(hospitalBuilder.build());
        var reads = new HospitalReadTools(client);
        var deepSeek = new DeepSeekClient(modelBuilder.build(), properties, mapper);
        var service = new AgentQueryService(deepSeek, reads);
        var historyBuilder = RestClient.builder().baseUrl("https://hospital.test");
        history = MockRestServiceServer.bindTo(historyBuilder).build();
        history.expect(org.springframework.test.web.client.ExpectedCount.manyTimes(),
                        requestTo("https://hospital.test/api/patient/agent-history"))
                .andExpect(org.springframework.test.web.client.match.MockRestRequestMatchers.method(HttpMethod.POST))
                .andRespond(request -> {
                    recordedHistory = true;
                    var content = mapper.readTree(((org.springframework.mock.http.client.MockClientHttpRequest) request).getBodyAsBytes());
                    org.junit.jupiter.api.Assertions.assertEquals(2, content.size());
                    org.junit.jupiter.api.Assertions.assertTrue(content.path("question").isTextual());
                    org.junit.jupiter.api.Assertions.assertTrue(content.path("reply").isTextual());
                    return withSuccess("{\"id\":42}", MediaType.APPLICATION_JSON).createResponse(request);
                });
        mvc = MockMvcBuilders.standaloneSetup(new AgentController(deepSeek, service,
                new org.example.hospitalagent.controller.BookingConfirmations(client), new PatientActionConfirmations(client, reads),
                new AgentHistory(new HospitalApiClient(historyBuilder.build()))))
                .setControllerAdvice(new AgentExceptionHandler()).build();
    }

    private void intent(String kind, String parameters) throws Exception {
        intent(kind, parameters, org.hamcrest.Matchers.equalTo("测试问题"));
    }

    private void intent(String kind, String parameters, org.hamcrest.Matcher<String> message) throws Exception {
        var response = mapper.createObjectNode();
        var assistant = response.putArray("choices").addObject().putObject("message").put("role","assistant");
        if ("unknown".equals(kind)) assistant.put("content","{\"reply\":\"请说明需求\",\"options\":[]}");
        else assistant.putArray("tool_calls").addObject().put("id","call-1").put("type","function")
                .putObject("function").put("name",kind).put("arguments",parameters);
        model.expect(requestTo("https://model.test/chat"))
                .andExpect(header("Authorization", "Bearer model-test"))
                .andExpect(org.springframework.test.web.client.match.MockRestRequestMatchers.jsonPath("$.messages[1].content").value(message))
                .andRespond(withSuccess(response.toString(), MediaType.APPLICATION_JSON));
    }

    private void hospital(String path, String data) {
        hospital.expect(requestTo("https://hospital.test" + path))
                .andRespond(withSuccess("{\"code\":200,\"data\":" + data + "}", MediaType.APPLICATION_JSON));
    }

    private void noDoctorSchedules(int... departmentIds) {
        LocalDate today = LocalDate.now(ZoneId.of("Asia/Shanghai"));
        for (int id : departmentIds) {
            hospital("/api/patient/schedules/all?deptId=" + id + "&startDate=" + today + "&endDate=" + today.plusDays(6), "[]");
        }
    }

    private ResultActions chat(String token) throws Exception {
        var request = post("/api/agent/chat").contentType(MediaType.APPLICATION_JSON)
                .content("{\"message\":\"测试问题\"}".getBytes(StandardCharsets.UTF_8));
        if (token != null) request.header("Authorization", token);
        return mvc.perform(request);
    }

    private void verify() { model.verify(); hospital.verify(); }

    @Test void successfulPatientChatSavesTheExactExchangeWithCurrentCredentials() throws Exception {
        history.reset();
        history.expect(requestTo("https://hospital.test/api/patient/agent-history"))
                .andExpect(header("Authorization", "Bearer patient-a"))
                .andExpect(org.springframework.test.web.client.match.MockRestRequestMatchers.content()
                        .json("{\"question\":\"测试问题\",\"reply\":\"请说明需求\"}",
                                org.springframework.test.json.JsonCompareMode.STRICT))
                .andRespond(withSuccess("{\"id\":42}", MediaType.APPLICATION_JSON));
        intent("unknown", "{}");
        chat("Bearer patient-a").andExpect(status().isOk())
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.header()
                        .doesNotExist("X-Agent-History-Status"))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.header()
                        .string("X-Agent-History-Id", "42"));
        history.verify();
        verify();
    }

    @Test void anonymousChatDoesNotSaveAnExchange() throws Exception {
        intent("unknown", "{}");
        chat(null).andExpect(status().isOk());
        org.junit.jupiter.api.Assertions.assertFalse(recordedHistory);
        verify();
    }

    @Test void historyStorageFailureStillReturnsModelReplyAndStatus() throws Exception {
        history.reset();
        history.expect(requestTo("https://hospital.test/api/patient/agent-history"))
                .andRespond(withStatus(HttpStatus.SERVICE_UNAVAILABLE));
        intent("unknown", "{}");
        chat("Bearer patient-a").andExpect(status().isOk())
                .andExpect(jsonPath("$.reply").value("请说明需求"))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.header()
                        .string("X-Agent-History-Status", "unavailable"));
        history.verify();
        verify();
    }

    /** 对话只准备操作，同一个确认码只能由原患者使用一次。 */
    @ParameterizedTest
    @CsvSource({
            "cancel,booked,cancel,cancel",
            "review_changes,pending_patient_confirm,confirm_reassign,confirm-reassign",
            "review_changes,pending_patient_confirm,reject_reassign,reject-reassign",
            "review_changes,waiting_patient_action,acknowledge_cancel,acknowledge-cancel"
    })
    void confirmsOnlyTheDisplayedAppointment(String action, String status, String key, String hospitalAction) throws Exception {
        intent("manage_appointments", "{\"action\":\"" + action + "\",\"appointmentId\":999}");
        String records = "[{\"appointmentId\":47,\"status\":\"" + status + "\",\"doctorName\":\"私有医生\"}]";
        hospital("/api/patient/appointment/list", records);
        hospital("/api/patient/appointment/list", records);
        hospital.expect(requestTo("https://hospital.test/api/patient/appointment/" + hospitalAction + "?appointmentId=47"))
                .andExpect(org.springframework.test.web.client.match.MockRestRequestMatchers.method(HttpMethod.PUT))
                .andExpect(header("Authorization", "Bearer patient-a"))
                .andRespond(withSuccess("{\"code\":200,\"data\":\"医院操作成功\"}", MediaType.APPLICATION_JSON));
        String token = actionToken(chat("Bearer patient-a"), key);
        org.junit.jupiter.api.Assertions.assertFalse(toolPayload.toString().contains("私有医生"));
        org.junit.jupiter.api.Assertions.assertFalse(toolPayload.toString().contains(token));
        confirmAction(token, "Bearer patient-b", null).andExpect(status().isConflict());
        confirmAction(token, "Bearer patient-a", null).andExpect(status().isOk())
                .andExpect(jsonPath("$.message").value("医院操作成功"));
        confirmAction(token, "Bearer patient-a", null).andExpect(status().isConflict());
        verify();
    }

    @Test void rejectsAnAppointmentThatChangedAfterSelection() throws Exception {
        intent("manage_appointments", "{\"action\":\"cancel\"}");
        hospital("/api/patient/appointment/list", "[{\"appointmentId\":47,\"status\":\"booked\"}]");
        hospital("/api/patient/appointment/list", "[{\"appointmentId\":47,\"status\":\"cancelled\"}]");
        String token = actionToken(chat("Bearer patient-a"), "cancel");
        confirmAction(token, "Bearer patient-a", null).andExpect(status().isConflict());
        verify();
    }

    @Test void sendsNotesOnlyOnConfirmationAndEncodesQueryTextOnce() throws Exception {
        intent("manage_appointments", "{\"action\":\"edit_notes\"}");
        String records = "[{\"appointmentId\":47,\"status\":\"booked\"}]";
        hospital("/api/patient/appointment/list", records);
        hospital("/api/patient/appointment/list", records);
        hospital.expect(requestTo(org.hamcrest.Matchers.allOf(
                        org.hamcrest.Matchers.containsString("/api/patient/appointment/update-notes?"),
                        org.hamcrest.Matchers.containsString("appointmentId=47"),
                        org.hamcrest.Matchers.containsString("notes=%E5%A4%87%E6%B3%A8%20%2B%26"))))
                .andExpect(org.springframework.test.web.client.match.MockRestRequestMatchers.method(HttpMethod.PUT))
                .andRespond(withSuccess("{\"code\":200,\"data\":\"备注修改成功\"}", MediaType.APPLICATION_JSON));
        confirmAction(actionToken(chat("Bearer patient-a"), "edit_notes"), "Bearer patient-a", "备注 +&")
                .andExpect(status().isOk());
        verify();
    }

    @Test void joinsWaitlistWithTheSelectedScheduleAndNoPatientId() throws Exception {
        intent("query_waitlist_schedules", "{}");
        LocalDate today = LocalDate.now(ZoneId.of("Asia/Shanghai"));
        String rows = "[{\"scheduleId\":47,\"doctorId\":31,\"deptId\":11,\"workDate\":\"" + today
                + "\",\"timeSlot\":0,\"canWaitlist\":true,\"remainingWaitlistSlots\":4}]";
        String path = "/api/waitlist/fully-booked-schedules?";
        hospital(path + "startDate=" + today + "&endDate=" + today.plusDays(6), rows);
        hospital(path + "deptId=11&doctorId=31&startDate=" + today + "&endDate=" + today, rows);
        hospital.expect(requestTo("https://hospital.test/api/waitlist/create"))
                .andExpect(org.springframework.test.web.client.match.MockRestRequestMatchers.method(HttpMethod.POST))
                .andExpect(org.springframework.test.web.client.match.MockRestRequestMatchers.content()
                        .json("{\"scheduleId\":47}", org.springframework.test.json.JsonCompareMode.STRICT))
                .andRespond(withSuccess("{\"code\":200,\"message\":\"候补成功\",\"data\":{}}", MediaType.APPLICATION_JSON));
        confirmAction(actionToken(chat("Bearer patient-a"), "join_waitlist"), "Bearer patient-a", null)
                .andExpect(status().isOk()).andExpect(jsonPath("$.message").value("候补成功"));
        verify();
    }

    @Test void hospitalRejectionDoesNotMarkWaitlistCancellationSuccessful() throws Exception {
        intent("query_waitlist_records", "{}");
        String records = "[{\"waitId\":47,\"status\":\"waiting\",\"patientId\":93,\"queuePosition\":2}]";
        hospital("/api/waitlist/my-detail", records);
        hospital("/api/waitlist/my-detail", records);
        hospital.expect(requestTo("https://hospital.test/api/waitlist/cancel/47"))
                .andExpect(org.springframework.test.web.client.match.MockRestRequestMatchers.method(HttpMethod.POST))
                .andRespond(withSuccess("{\"code\":400,\"message\":\"候补已经转正\"}", MediaType.APPLICATION_JSON));
        var response = chat("Bearer patient-a").andExpect(jsonPath("$.data[0].patientId").doesNotExist());
        confirmAction(actionToken(response, "leave_waitlist"), "Bearer patient-a", null)
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.message").value("候补已经转正"));
        verify();
    }

    private String actionToken(ResultActions response, String key) throws Exception {
        return mapper.readTree(response.andExpect(status().isOk()).andReturn().getResponse().getContentAsByteArray())
                .at("/data/0/actionTokens/" + key).textValue();
    }

    private ResultActions confirmAction(String token, String auth, String details) throws Exception {
        var payload = mapper.createObjectNode().put("confirmToken", token);
        if (details != null) payload.put("details", details);
        return mvc.perform(post("/api/agent/actions/confirm").header("Authorization", auth)
                .contentType(MediaType.APPLICATION_JSON).content(payload.toString()));
    }

    @Test void maleFollowUpRetainsHpvTopicAndRecoversFromUnavailableTool() throws Exception {
        intent("unsupported_department_search", "{}", org.hamcrest.Matchers.allOf(
                org.hamcrest.Matchers.containsString("人类乳头瘤病毒"),
                org.hamcrest.Matchers.containsString("我是男性患者，需要相关科室")));
        model.expect(requestTo("https://model.test/chat"))
                .andExpect(org.springframework.test.web.client.match.MockRestRequestMatchers.jsonPath("$.tool_choice").value("none"))
                .andRespond(withSuccess(mapper.writeValueAsString(java.util.Map.of("choices", java.util.List.of(
                        java.util.Map.of("message", java.util.Map.of("content",
                                "{\"reply\":\"现有院内资料无法确认接诊科室，请联系导诊台核实。\",\"options\":[],\"recommendedDeptIds\":[]}"))))),
                        MediaType.APPLICATION_JSON));
        mvc.perform(post("/api/agent/chat").contentType(MediaType.APPLICATION_JSON).content("""
                {"message":"我是男性患者，需要相关科室","context":{"intent":"query_departments","recentQuestions":["人类乳头瘤病毒"]}}
                """.getBytes(StandardCharsets.UTF_8))).andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("needs_clarification")).andExpect(jsonPath("$.data").isEmpty());
        verify();
    }

    @Test void recoversMissingDoctorOrderWhenDirectoryAndRecommendationDiffer() throws Exception {
        omitInitialDoctorOrder = true;
        intent("query_doctors", "{\"departmentKeyword\":\"内科\"}");
        hospital("/api/departments/all", TREE);
        hospital("/api/doctor/list", DOCTORS);
        noDoctorSchedules(11, 12);
        chat(null).andExpect(status().isOk())
                .andExpect(jsonPath("$.data[0].doctorId").value(31))
                .andExpect(jsonPath("$.parameters.recommendedDoctorIds[0]").value(32))
                .andExpect(jsonPath("$.parameters.recommendedDoctorIds[1]").value(31));
        verify();
    }

    @Test void modelReceivesPublicSpecialtyWithTheCorrectDoctor() throws Exception {
        intent("query_doctors", "{\"departmentKeyword\":\"呼吸内科\"}");
        hospital("/api/departments/all", TREE);
        hospital("/api/doctor/list", """
                [{"doctorId":31,"deptId":11,"doctorName":"王明","deptName":"呼吸内科",
                  "bio":"擅长哮喘的诊治","phone":"private","email":"private"}]
                """);
        noDoctorSchedules(11);
        chat(null).andExpect(status().isOk());
        var doctor = toolPayload.at("/sample/0");
        org.junit.jupiter.api.Assertions.assertEquals(31, doctor.path("doctorId").asInt());
        org.junit.jupiter.api.Assertions.assertEquals("王明", doctor.path("doctorName").asText());
        org.junit.jupiter.api.Assertions.assertEquals("擅长哮喘的诊治", doctor.path("bio").asText());
        org.junit.jupiter.api.Assertions.assertFalse(doctor.has("phone") || doctor.has("email"));
        verify();
    }

    @Test void continuesFromLatestPrivateRecordWithoutSendingRecordToModel() throws Exception {
        intent("query_appointment_records", "{}");
        intent("query_appointment_records", "{\"recordView\":\"next\"}",
                org.hamcrest.Matchers.allOf(org.hamcrest.Matchers.containsString("继续看"),
                        org.hamcrest.Matchers.containsString("query_appointment_records"),
                        org.hamcrest.Matchers.not(org.hamcrest.Matchers.containsString("afterAppointmentId"))));
        String rows = "[{\"appointmentId\":55,\"status\":\"booked\",\"appointmentTime\":\"2099年01月01日 下午\",\"bookingTime\":\"2026-10-01\"},{\"appointmentId\":12,\"status\":\"booked\",\"appointmentTime\":\"2099年01月01日 上午\",\"bookingTime\":\"2026-11-01\"}]";
        hospital("/api/patient/appointment/list", rows);
        hospital("/api/patient/appointment/list", rows);
        chat("Bearer patient-test").andExpect(jsonPath("$.data.length()").value(1))
                .andExpect(jsonPath("$.parameters.total").value(2)).andExpect(jsonPath("$.data[0].appointmentId").value(12));
        mvc.perform(post("/api/agent/chat").contentType(MediaType.APPLICATION_JSON)
                        .header("Authorization","Bearer patient-test").content("""
                                {"message":"继续看","context":{"intent":"query_appointment_records","afterAppointmentId":12}}
                                """.getBytes(StandardCharsets.UTF_8))).andExpect(status().isOk())
                .andExpect(jsonPath("$.data[0].appointmentId").value(55)).andExpect(jsonPath("$.parameters.hasMore").value(false));
        verify();
    }

    @Test void parentDepartmentAsksBeforeQueryingSchedules() throws Exception {
        intent("query_available_schedules", "{\"departmentKeyword\":\"内科\"}");
        hospital("/api/departments/all", TREE);
        chat(null).andExpect(status().isOk()).andExpect(jsonPath("$.status").value("needs_clarification"))
                .andExpect(jsonPath("$.candidates[0].deptName").value("呼吸内科"));
        verify();
    }

    @Test void onlyTheSelectingPatientCanConfirmOnce() throws Exception {
        intent("query_available_schedules", "{\"doctorKeyword\":\"李华\"}");
        hospital("/api/doctor/list", DOCTORS);
        LocalDate day = LocalDate.now(ZoneId.of("Asia/Shanghai"));
        String row = "{\"scheduleId\":9,\"deptId\":20,\"doctorId\":33,\"appointmentTypeId\":1,\"workDate\":\"" + day
                + "\",\"timeSlot\":0,\"status\":\"open\",\"availableSlots\":1}";
        hospital("/api/patient/schedules/available?doctorId=33&startDate=" + day + "&endDate=" + day.plusDays(6), "[" + row + "]");
        hospital("/api/patient/schedules/9", row);
        hospital.expect(requestTo("https://hospital.test/api/patient/appointment/create"))
                .andExpect(header("Authorization", "Bearer patient-a"))
                .andExpect(org.springframework.test.web.client.match.MockRestRequestMatchers.jsonPath("$.scheduleId").value(9))
                .andRespond(withSuccess("{\"code\":200,\"data\":{\"appointmentId\":123}}", MediaType.APPLICATION_JSON));
        String key = mapper.readTree(chat("Bearer patient-a").andReturn().getResponse().getContentAsByteArray())
                .at("/data/0/confirmToken").textValue();
        String body = mapper.createObjectNode().put("confirmToken", key).toString();
        var endpoint = "/api/agent/appointments/confirm";
        mvc.perform(post(endpoint).contentType(MediaType.APPLICATION_JSON).content(body).header("Authorization","Bearer patient-b"))
                .andExpect(status().isConflict());
        mvc.perform(post(endpoint).contentType(MediaType.APPLICATION_JSON).content(body).header("Authorization","Bearer patient-a"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.appointmentId").value(123));
        mvc.perform(post(endpoint).contentType(MediaType.APPLICATION_JSON).content(body).header("Authorization","Bearer patient-a"))
                .andExpect(status().isConflict());
        verify();
    }

    @Test void listsRealDepartments() throws Exception {
        intent("query_departments", "{}");
        hospital("/api/departments/all", TREE);
        chat(null).andExpect(status().isOk()).andExpect(jsonPath("$.status").value("completed"))
                .andExpect(jsonPath("$.data[0].deptId").value(10))
                .andExpect(jsonPath("$.data[0].children[1].deptId").value(12));
        verify();
    }

    @Test void recentlyRequestedCountControlsActualRowsAndOptions() throws Exception {
        intent("query_appointment_records", "{\"limit\":2}", org.hamcrest.Matchers.equalTo("我最近两条预约"));
        hospital("/api/patient/appointment/list","""
                [
                {"appointmentId":1,"status":"booked","appointmentTime":"2099年12月31日 上午"},
                {"appointmentId":2,"status":"booked","appointmentTime":"2099年01月01日 下午"},
                {"appointmentId":3,"status":"booked","appointmentTime":"2099年01月01日 上午"},
                {"appointmentId":4,"status":"booked","appointmentTime":"2000年01月01日 上午"},
                {"appointmentId":5,"status":"no_show","appointmentTime":"2000年01月01日 下午"},
                {"appointmentId":6,"status":"pending","appointmentTime":"2099年01月01日 上午"}
                ]
                """);
        mvc.perform(post("/api/agent/chat").contentType(MediaType.APPLICATION_JSON)
                .header("Authorization","Bearer patient-test").content("{\"message\":\"我最近两条预约\"}".getBytes(StandardCharsets.UTF_8)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.length()").value(2))
                .andExpect(jsonPath("$.parameters.total").value(3)).andExpect(jsonPath("$.parameters.shown").value(2))
                .andExpect(jsonPath("$.data[0].visitWeekday").value("周四"))
                .andExpect(jsonPath("$.data[0].appointmentId").value(3)).andExpect(jsonPath("$.data[1].appointmentId").value(2))
                .andExpect(jsonPath("$.parameters.statusCounts.pending").value(1))
                .andExpect(jsonPath("$.options[0]").value("继续看"));
        verify();
    }

    @Test void switchesFromUpcomingToUnpaidWithoutReusingOldCursor() throws Exception {
        intent("query_appointment_records", "{\"recordGroup\":\"pending\"}", org.hamcrest.Matchers.containsString("看看待支付的"));
        hospital("/api/patient/appointment/list", """
                [{"appointmentId":1,"status":"booked","appointmentTime":"2099年01月01日 上午"},
                 {"appointmentId":2,"status":"pending","appointmentTime":"2099年01月02日 上午"}]
                """);
        mvc.perform(post("/api/agent/chat").contentType(MediaType.APPLICATION_JSON).header("Authorization","Bearer patient-test")
                .content("""
                        {"message":"看看待支付的","context":{"intent":"query_appointment_records","recordGroup":"upcoming","afterAppointmentId":1}}
                        """.getBytes(StandardCharsets.UTF_8))).andExpect(status().isOk())
                .andExpect(jsonPath("$.data[0].appointmentId").value(2)).andExpect(jsonPath("$.parameters.total").value(1));
        verify();
    }

    @Test void includesChildDoctorsAndIgnoresInventedIds() throws Exception {
        intent("query_doctors", "{\"departmentKeyword\":\"内科\",\"deptId\":999}");
        hospital("/api/departments/all", TREE);
        hospital("/api/doctor/list", DOCTORS);
        noDoctorSchedules(11, 12);
        chat(null).andExpect(status().isOk()).andExpect(jsonPath("$.parameters.deptId").value(10))
                .andExpect(jsonPath("$.data.length()").value(2))
                .andExpect(jsonPath("$.data[0].phone").doesNotExist());
        verify();
    }

    @Test void ambiguousDoctorDoesNotQuerySchedules() throws Exception {
        intent("query_available_schedules", "{\"doctorKeyword\":\"王明\"}");
        hospital("/api/doctor/list", DOCTORS);
        chat(null).andExpect(status().isOk()).andExpect(jsonPath("$.status").value("needs_clarification"))
                .andExpect(jsonPath("$.candidates.length()").value(2))
                .andExpect(jsonPath("$.candidates[0].phone").doesNotExist());
        verify();
    }

    @Test void resolvesDoctorWithinDepartmentAndUsesActualId() throws Exception {
        String tomorrow = LocalDate.now(ZoneId.of("Asia/Shanghai")).plusDays(1).toString();
        intent("query_available_schedules", "{\"departmentKeyword\":\"呼吸内科\",\"doctorKeyword\":\"王明\",\"doctorId\":999,\"startDate\":\"" + tomorrow + "\",\"endDate\":\"" + tomorrow + "\"}");
        hospital("/api/departments/all", TREE);
        hospital("/api/doctor/list", DOCTORS);
        hospital("/api/patient/schedules/available?doctorId=31&startDate=" + tomorrow + "&endDate=" + tomorrow,
                "[{\"scheduleId\":91,\"doctorId\":31,\"availableSlots\":4}]");
        chat(null).andExpect(status().isOk()).andExpect(jsonPath("$.parameters.doctorId").value(31))
                .andExpect(jsonPath("$.data[0].availableSlots").value(4));
        verify();
    }

    @Test void aggregatesParentSchedules() throws Exception {
        intent("query_available_schedules", "{\"departmentKeyword\":\"内科\",\"includeChildren\":true}");
        hospital("/api/departments/all", TREE);
        LocalDate today = LocalDate.now(ZoneId.of("Asia/Shanghai"));
        for (int id : new int[]{10, 11, 12}) {
            hospital("/api/patient/schedules/available?deptId=" + id + "&startDate=" + today + "&endDate=" + today.plusDays(6),
                    id == 10 ? "[]" : "[{\"scheduleId\":" + id + "}]");
        }
        chat(null).andExpect(status().isOk()).andExpect(jsonPath("$.data.length()").value(2))
                .andExpect(jsonPath("$.parameters.deptIds.length()").value(3));
        verify();
    }

    @Test void ambiguousDepartmentReturnsCandidates() throws Exception {
        intent("query_doctors", "{\"departmentKeyword\":\"神经\"}");
        hospital("/api/departments/all", "[{\"deptId\":12,\"deptName\":\"神经内科\"},{\"deptId\":21,\"deptName\":\"神经外科\"}]");
        chat(null).andExpect(status().isOk()).andExpect(jsonPath("$.status").value("needs_clarification"))
                .andExpect(jsonPath("$.candidates.length()").value(2));
        verify();
    }

    @Test void missingEntityDoesNotCallHospital() throws Exception {
        intent("query_available_schedules", "{}");
        chat(null).andExpect(status().isOk()).andExpect(jsonPath("$.status").value("needs_clarification"));
        verify();
    }

    @Test void unsupportedIntentDoesNotCallHospital() throws Exception {
        intent("unknown", "{}");
        chat(null).andExpect(status().isOk()).andExpect(jsonPath("$.status").value("needs_clarification"));
        verify();
    }

    @Test void showsOnlyVerifiedRecommendationsInModelOrder() throws Exception {
        rankedIds = mapper.readTree("[12,999,12,11]");
        intent("query_departments", "{\"symptom\":\"头晕\"}");
        hospital("/api/departments/all", TREE);
        chat(null).andExpect(status().isOk()).andExpect(jsonPath("$.data.length()").value(2))
                .andExpect(jsonPath("$.data[0].deptId").value(12)).andExpect(jsonPath("$.data[1].deptId").value(11))
                .andExpect(jsonPath("$.candidates").isEmpty());
        verify();
    }

    @Test void symptomDoesNotInventDepartment() throws Exception {
        intent("query_departments", "{\"symptom\":\"感冒\"}");
        hospital("/api/departments/all", TREE);
        chat(null).andExpect(status().isOk()).andExpect(jsonPath("$.status").value("needs_clarification"))
                .andExpect(jsonPath("$.parameters.deptId").doesNotExist()).andExpect(jsonPath("$.data").isEmpty())
                .andExpect(jsonPath("$.candidates").isEmpty());
        verify();
    }

    @Test void invalidDatesDoNotCallHospital() throws Exception {
        intent("query_available_schedules", "{\"departmentKeyword\":\"内科\",\"startDate\":\"明天\"}");
        chat(null).andExpect(status().isOk()).andExpect(jsonPath("$.status").value("needs_clarification"));
        verify();
    }

    @Test void wrongParameterTypesFailWithoutQuery() throws Exception {
        intent("query_doctors", "{\"departmentKeyword\":123}");
        chat(null).andExpect(status().isBadGateway());
        verify();
    }

    @Test void appointmentRequiresCurrentToken() throws Exception {
        intent("query_appointment_records", "{\"patientId\":999,\"authorization\":\"Bearer invented\"}");
        chat(null).andExpect(status().isUnauthorized());
        verify();
    }

    @Test void appointmentForwardsOnlyCurrentTokenAndFiltersIdentity() throws Exception {
        intent("query_appointment_records", "{\"patientId\":999}");
        hospital.expect(requestTo("https://hospital.test/api/patient/appointment/list"))
                .andExpect(header("Authorization", "Bearer current-patient"))
                .andRespond(withSuccess("{\"code\":200,\"data\":[{\"appointmentId\":7,\"status\":\"booked\",\"appointmentTime\":\"2099年01月01日 上午\",\"patientId\":8,\"patientName\":\"private\"}]}", MediaType.APPLICATION_JSON));
        chat("Bearer current-patient").andExpect(status().isOk()).andExpect(jsonPath("$.parameters.total").value(1))
                .andExpect(jsonPath("$.data[0].appointmentId").value(7))
                .andExpect(jsonPath("$.data[0].patientId").doesNotExist());
        verify();
    }

    @Test void hospitalFailureIsNotEmptySuccess() throws Exception {
        intent("query_departments", "{}");
        hospital.expect(requestTo("https://hospital.test/api/departments/all")).andRespond(withStatus(HttpStatus.SERVICE_UNAVAILABLE));
        chat(null).andExpect(status().isBadGateway());
        verify();
    }

    @Test void emptyResultsAreExplicit() throws Exception {
        intent("query_doctors", "{\"departmentKeyword\":\"内科\"}");
        hospital("/api/departments/all", TREE);
        hospital("/api/doctor/list", "[]");
        chat(null).andExpect(status().isOk()).andExpect(jsonPath("$.status").value("completed"))
                .andExpect(jsonPath("$.data").isEmpty()).andExpect(jsonPath("$.reply").value("根据查询结果展示。"));
        verify();
    }

    @Test void pastDatesClarifyBeforeHospitalLookup() throws Exception {
        String yesterday = LocalDate.now(ZoneId.of("Asia/Shanghai")).minusDays(1).toString();
        intent("query_available_schedules", "{\"departmentKeyword\":\"内科\",\"startDate\":\"" + yesterday + "\",\"endDate\":\"" + yesterday + "\"}");
        chat(null).andExpect(status().isOk()).andExpect(jsonPath("$.status").value("needs_clarification"));
        verify();
    }

    @Test void failingChildQueryDoesNotReturnPartialSuccess() throws Exception {
        intent("query_available_schedules", "{\"departmentKeyword\":\"内科\",\"includeChildren\":true}");
        hospital("/api/departments/all", TREE);
        LocalDate today = LocalDate.now(ZoneId.of("Asia/Shanghai"));
        String dates = "&startDate=" + today + "&endDate=" + today.plusDays(6);
        hospital("/api/patient/schedules/available?deptId=10" + dates, "[{\"scheduleId\":90}]");
        hospital.expect(requestTo("https://hospital.test/api/patient/schedules/available?deptId=11" + dates))
                .andRespond(withSuccess("{\"code\":500,\"data\":null}", MediaType.APPLICATION_JSON));
        chat(null).andExpect(status().isBadGateway()).andExpect(jsonPath("$.data").doesNotExist());
        verify();
    }

    @Test void malformedInputDoesNotReachModel() throws Exception {
        mvc.perform(post("/api/agent/chat").contentType(MediaType.APPLICATION_JSON).content("{\"message\":\"??\"}"))
                .andExpect(status().isBadRequest());
        mvc.perform(post("/api/agent/chat").contentType(MediaType.APPLICATION_JSON).content("{\"message\":\" \"}"))
                .andExpect(status().isBadRequest());
        verify();
    }
}
