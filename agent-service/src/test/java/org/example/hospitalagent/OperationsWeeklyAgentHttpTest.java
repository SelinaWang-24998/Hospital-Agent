package org.example.hospitalagent;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.example.hospitalagent.agent.DeepSeekClient;
import org.example.hospitalagent.agent.OperationsWeeklyAgent;
import org.example.hospitalagent.client.HospitalApiClient;
import org.example.hospitalagent.config.AgentProperties;
import org.example.hospitalagent.controller.AgentExceptionHandler;
import org.example.hospitalagent.controller.OperationsWeeklyAgentController;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.client.RestClient;

import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** Verifies admin gating and that invented model figures cannot be shown as hospital facts. */
class OperationsWeeklyAgentHttpTest {
    private static final String HOSPITAL = "https://hospital.test/api/admin/operations-weekly";
    private static final String MODEL = "https://model.test/chat";
    private static final String ENDPOINT = "/api/agent/operations-weekly/chat";
    private final ObjectMapper json = new ObjectMapper();
    private MockRestServiceServer hospital;
    private MockRestServiceServer model;
    private MockMvc mvc;

    @BeforeEach void setup() {
        var hospitalBuilder = RestClient.builder();
        hospital = MockRestServiceServer.bindTo(hospitalBuilder).build();
        var modelBuilder = RestClient.builder();
        model = MockRestServiceServer.bindTo(modelBuilder).build();
        var props = new AgentProperties();
        props.setDeepseekApiUrl(MODEL);
        props.setDeepseekApiKey("test-model");
        var agent = new OperationsWeeklyAgent(new HospitalApiClient(hospitalBuilder.baseUrl("https://hospital.test").build()),
                new DeepSeekClient(modelBuilder.build(), props, json), json);
        mvc = MockMvcBuilders.standaloneSetup(new OperationsWeeklyAgentController(agent))
                .setControllerAdvice(new AgentExceptionHandler()).build();
    }

    @Test void checksHospitalAuthorizationBeforeCallingModel() throws Exception {
        hospital.expect(requestTo(HOSPITAL)).andExpect(header("Authorization", "Bearer patient"))
                .andRespond(withStatus(HttpStatus.FORBIDDEN));
        mvc.perform(post(ENDPOINT).header("Authorization", "Bearer patient")
                .contentType(MediaType.APPLICATION_JSON).content("{\"question\":\"查周报\"}"))
                .andExpect(status().isForbidden());
        model.verify();
        hospital.verify();
    }

    @Test void ranksAndExplainsTheActualWeeklyComparison() throws Exception {
        hospital.expect(requestTo(HOSPITAL)).andExpect(header("Authorization", "Bearer admin"))
                .andRespond(withSuccess("""
                        {"weekStart":"2025-12-01","weekEnd":"2025-12-07","missingDays":[],"departments":[
                        {"deptId":1,"deptName":"外科","current":{"utilizationRate":72},"previous":{"utilizationRate":77}},
                        {"deptId":2,"deptName":"内科","current":{"utilizationRate":85},"previous":{"utilizationRate":60}},
                        {"deptId":3,"deptName":"眼科","current":{"utilizationRate":null},"previous":{"utilizationRate":90}}
                        ]}
                        """, MediaType.APPLICATION_JSON));
        mockAnswer("""
                {"supported":true,"weekStart":"2025-12-01","metric":"utilizationRate","order":"highest","limit":2}
                """);
        mockAnswer("{\"departmentIds\":[999,2],\"reply\":\"999%\"}");
        mvc.perform(post(ENDPOINT).header("Authorization", "Bearer admin").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"question\":\"利用率最高的两个科室和上期相比如何\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.findings[0].deptName").value("内科"))
                .andExpect(jsonPath("$.findings[0].change").value(25))
                .andExpect(jsonPath("$.findings[1].change").value(-5))
                .andExpect(jsonPath("$.reply").value(containsString("上升 25 个百分点")))
                .andExpect(jsonPath("$.reply").value(not(containsString("999"))));
        model.verify();
        hospital.verify();
    }

    private void mockAnswer(String answer) {
        var body = json.createObjectNode();
        body.putArray("choices").addObject().putObject("message").put("content", answer);
        model.expect(requestTo(MODEL)).andRespond(withSuccess(body.toString(), MediaType.APPLICATION_JSON));
    }
}
