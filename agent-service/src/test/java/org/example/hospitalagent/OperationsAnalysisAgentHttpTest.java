package org.example.hospitalagent;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.example.hospitalagent.agent.DeepSeekClient;
import org.example.hospitalagent.agent.OperationsAnalysisAgent;
import org.example.hospitalagent.client.HospitalApiClient;
import org.example.hospitalagent.config.AgentProperties;
import org.example.hospitalagent.controller.AgentExceptionHandler;
import org.example.hospitalagent.controller.OperationsAnalysisAgentController;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.client.RestClient;

import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** Verifies authorized tool routing and statistics taken solely from the checked dataset. */
class OperationsAnalysisAgentHttpTest {
    private static final String DATASET = "https://hospital.test/api/admin/operations-analysis";
    private static final String MODEL = "https://model.test/chat";
    private static final String ENDPOINT = "/api/agent/operations-analysis";
    private final ObjectMapper mapper = new ObjectMapper();
    private MockRestServiceServer hospital;
    private MockRestServiceServer model;
    private MockMvc mvc;

    @BeforeEach void setup() {
        var databaseClient = RestClient.builder().baseUrl("https://hospital.test");
        hospital = MockRestServiceServer.bindTo(databaseClient).build();
        var modelClient = RestClient.builder();
        model = MockRestServiceServer.bindTo(modelClient).build();
        var properties = new AgentProperties();
        properties.setDeepseekApiUrl(MODEL);
        properties.setDeepseekApiKey("test-model");
        var analyzer = new OperationsAnalysisAgent(new HospitalApiClient(databaseClient.build()),
                new DeepSeekClient(modelClient.build(), properties, mapper));
        mvc = MockMvcBuilders.standaloneSetup(new OperationsAnalysisAgentController(analyzer))
                .setControllerAdvice(new AgentExceptionHandler()).build();
    }

    @ParameterizedTest
    @CsvSource({"TREND,逐日趋势,line,50.0", "RANKING,科室排名,bar,50.0", "COMPARISON,前后期比较,bar,20.0"})
    void eachAnalysisProducesExpectedChartAndData(String tool, String title, String chart, double firstValue) throws Exception {
        dataset();
        var response = mapper.createObjectNode();
        response.putArray("choices").addObject().putObject("message").put("content",
                "{\"tool\":\"" + tool + "\",\"metric\":\"UTILIZATION\",\"departmentId\":999,\"value\":888}");
        model.expect(requestTo(MODEL)).andRespond(withSuccess(response.toString(), MediaType.APPLICATION_JSON));
        mvc.perform(post(ENDPOINT).header("Authorization", "Bearer admin").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"question\":\"分析利用率\"}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.scope").value("全部科室"))
                .andExpect(jsonPath("$.method").value(title)).andExpect(jsonPath("$.chart.kind").value(chart))
                .andExpect(jsonPath("$.chart.points[0].value").value(firstValue));
        model.verify();
        hospital.verify();
    }

    @Test void usesLocalTrendRuleWhenModelIsUnavailable() throws Exception {
        dataset();
        model.expect(requestTo(MODEL)).andRespond(withStatus(HttpStatus.SERVICE_UNAVAILABLE));
        mvc.perform(post(ENDPOINT).header("Authorization", "Bearer admin").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"question\":\"每天的预约记录数趋势\"}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.selection").value("本地规则"))
                .andExpect(jsonPath("$.chart.kind").value("line")).andExpect(jsonPath("$.rows[0].value").value(2));
        model.verify();
    }

    @Test void rejectsNonAdminBeforeModelPlanning() throws Exception {
        hospital.expect(requestTo(DATASET)).andRespond(withStatus(HttpStatus.FORBIDDEN));
        mvc.perform(post(ENDPOINT).header("Authorization", "Bearer patient").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"question\":\"查看趋势\"}"))
                .andExpect(status().isForbidden());
        hospital.verify();
        model.verify();
    }

    private void dataset() {
        hospital.expect(requestTo(DATASET)).andExpect(header("Authorization", "Bearer admin"))
                .andRespond(withSuccess("""
                        {"from":"2026-11-10","to":"2026-11-11","previousFrom":"2026-11-08","previousTo":"2026-11-09",
                         "quality":[],"daily":[
                         {"day":"2026-11-08","departmentId":1,"department":"内科","appointments":1,"cancellations":0,"capacity":10,"occupied":2},
                         {"day":"2026-11-10","departmentId":1,"department":"内科","appointments":2,"cancellations":0,"capacity":10,"occupied":5}
                        ]}
                        """, MediaType.APPLICATION_JSON));
    }
}
