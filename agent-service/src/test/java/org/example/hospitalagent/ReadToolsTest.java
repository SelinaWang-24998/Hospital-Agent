package org.example.hospitalagent;

import org.example.hospitalagent.client.HospitalApiClient;
import org.example.hospitalagent.tool.HospitalReadTools;
import org.example.hospitalagent.controller.*;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.client.RestClient;
import org.springframework.http.MediaType;
import org.springframework.http.HttpStatus;
import java.time.LocalDate;
import java.time.ZoneId;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.response.MockRestResponseCreators.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class ReadToolsTest {
    private MockRestServiceServer hospital;
    private MockMvc mvc;
    @BeforeEach void setup() {
        var builder = RestClient.builder().baseUrl("https://hospital.test");
        hospital = MockRestServiceServer.bindTo(builder).build();
        var tools = new HospitalReadTools(new HospitalApiClient(builder.build()));
        mvc = MockMvcBuilders.standaloneSetup(new ReadToolController(tools))
                .setControllerAdvice(new AgentExceptionHandler()).build();
    }
    @Test void departmentsKeepTreeButDropUnknownFields() throws Exception {
        hospital.expect(requestTo("https://hospital.test/api/departments/all"))
                .andRespond(withSuccess("{\"code\":200,\"data\":[{\"deptId\":1,\"secret\":\"hidden\",\"children\":[{\"deptId\":2}]}]}", MediaType.APPLICATION_JSON));
        mvc.perform(get("/api/agent/tools/departments")).andExpect(status().isOk())
                .andExpect(jsonPath("$.data[0].children[0].deptId").value(2))
                .andExpect(jsonPath("$.data[0].secret").doesNotExist());
        hospital.verify();
    }
    @Test void doctorsForwardCredentialAndDropContacts() throws Exception {
        hospital.expect(requestTo("https://hospital.test/api/doctor/dept/2"))
                .andExpect(header("Authorization", "Bearer test-only"))
                .andRespond(withSuccess("{\"code\":200,\"data\":[{\"doctorId\":3,\"phone\":\"private\",\"email\":\"private\"}]}", MediaType.APPLICATION_JSON));
        mvc.perform(get("/api/agent/tools/doctors?deptId=2").header("Authorization", "Bearer test-only"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data[0].doctorId").value(3))
                .andExpect(jsonPath("$.data[0].phone").doesNotExist()).andExpect(jsonPath("$.data[0].email").doesNotExist());
        hospital.verify();
    }
    @Test void invalidQueriesNeverReachHospital() throws Exception {
        mvc.perform(get("/api/agent/tools/doctors?deptId=0")).andExpect(status().isBadRequest());
        mvc.perform(get("/api/agent/tools/doctors")).andExpect(status().isBadRequest());
        mvc.perform(get("/api/agent/tools/schedules")).andExpect(status().isBadRequest());
        mvc.perform(get("/api/agent/tools/schedules?deptId=2&startDate=bad")).andExpect(status().isBadRequest());
        mvc.perform(get("/api/agent/tools/my-appointments")).andExpect(status().isUnauthorized());
        mvc.perform(get("/api/agent/tools/my-appointments?patientId=9").header("Authorization", "Bearer test-only"))
                .andExpect(status().isBadRequest());
        hospital.verify();
    }
    @Test void schedulesUseBoundedDefaultDates() throws Exception {
        LocalDate today = LocalDate.now(ZoneId.of("Asia/Shanghai"));
        hospital.expect(requestTo("https://hospital.test/api/patient/schedules/available?deptId=2&startDate=" + today + "&endDate=" + today.plusDays(6)))
                .andRespond(withSuccess("{\"code\":200,\"data\":[]}", MediaType.APPLICATION_JSON));
        mvc.perform(get("/api/agent/tools/schedules?deptId=2")).andExpect(status().isOk())
                .andExpect(jsonPath("$.data").isEmpty());
        mvc.perform(get("/api/agent/tools/schedules?deptId=2&endDate=" + today.plusDays(30)))
                .andExpect(status().isBadRequest());
        hospital.verify();
    }
    @Test void appointmentsRemovePatientIdentity() throws Exception {
        hospital.expect(requestTo("https://hospital.test/api/patient/appointment/list"))
                .andExpect(header("Authorization", "Bearer patient-test"))
                .andRespond(withSuccess("{\"code\":200,\"data\":[{\"appointmentId\":7,\"patientId\":9,\"patientName\":\"private\",\"remarks\":\"private\"}]}", MediaType.APPLICATION_JSON));
        mvc.perform(get("/api/agent/tools/my-appointments").header("Authorization", "Bearer patient-test"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data[0].appointmentId").value(7))
                .andExpect(jsonPath("$.data[0].patientId").doesNotExist())
                .andExpect(jsonPath("$.data[0].patientName").doesNotExist())
                .andExpect(jsonPath("$.data[0].remarks").doesNotExist());
        hospital.verify();
    }
    @Test void upstreamUnauthorizedDoesNotBecome500() throws Exception {
        hospital.expect(requestTo("https://hospital.test/api/patient/appointment/list"))
                .andRespond(withStatus(HttpStatus.UNAUTHORIZED));
        mvc.perform(get("/api/agent/tools/my-appointments").header("Authorization", "Bearer expired"))
                .andExpect(status().isUnauthorized());
        hospital.verify();
    }
    @Test void businessFailureIsNotAnEmptySuccess() throws Exception {
        hospital.expect(requestTo("https://hospital.test/api/departments/all"))
                .andRespond(withSuccess("{\"code\":400,\"message\":\"internal detail\",\"data\":null}", MediaType.APPLICATION_JSON));
        mvc.perform(get("/api/agent/tools/departments")).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.data").doesNotExist());
        hospital.verify();
    }
}
