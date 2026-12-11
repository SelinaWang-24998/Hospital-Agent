package org.example.hospitalagent;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.example.hospitalagent.agent.DeepSeekClient;
import org.example.hospitalagent.config.AgentProperties;
import org.example.hospitalagent.controller.AgentController;
import org.example.hospitalagent.agent.AgentQueryService;
import org.example.hospitalagent.tool.HospitalReadTools;
import org.example.hospitalagent.client.HospitalApiClient;
import org.example.hospitalagent.controller.AgentExceptionHandler;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.client.RestClient;

import java.nio.charset.StandardCharsets;

import static org.hamcrest.Matchers.containsString;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.jsonPath;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** 验证原文被送到模型，以及接口返回模型意图和参数。 */
class AgentIntentHttpTest {
    private static final String DEEPSEEK_URL = "https://deepseek.test/chat/completions";
    private final ObjectMapper mapper = new ObjectMapper();
    private MockRestServiceServer upstream;
    private MockMvc mvc;

    @BeforeEach
    void setUp() {
        var builder = RestClient.builder();
        upstream = MockRestServiceServer.bindTo(builder).build();
        var properties = new AgentProperties();
        properties.setDeepseekApiUrl(DEEPSEEK_URL);
        properties.setDeepseekApiKey("test-only");
        var client = new DeepSeekClient(builder.build(), properties, mapper);
        var hospitalBuilder = RestClient.builder().baseUrl("https://hospital.test");
        var hospital = new HospitalApiClient(hospitalBuilder.build());
        var reads = new HospitalReadTools(hospital);
        var queryService = new AgentQueryService(client, reads);
        mvc = MockMvcBuilders.standaloneSetup(new AgentController(client, queryService,
                new org.example.hospitalagent.controller.BookingConfirmations(hospital),
                new org.example.hospitalagent.controller.PatientActionConfirmations(hospital, reads),
                new org.example.hospitalagent.agent.AgentHistory(hospital)))
                .setControllerAdvice(new AgentExceptionHandler())
                .build();
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', textBlock = """
            内科 | query_departments | {"departmentKeyword":"内科"}
            有什么科室啊 | query_departments | {}
            内科有什么专家 | query_doctors | {"departmentKeyword":"内科"}
            明天还有内科号儿吗 | query_available_schedules | {"departmentKeyword":"内科","startDate":"2026-12-10","endDate":"2026-12-10"}
            我预约了什么时候的号儿 | query_appointment_records | {}
            医生，我头痛 | unknown | {"symptom":"头痛"}
            感冒了挂什么号啊 | query_departments | {"symptom":"感冒"}
            导医台在哪儿 | unknown | {}
            """)
    void forwardsChineseInputAndReturnsModelResult(String message, String intent, String parameters) throws Exception {
        var expected = mapper.createObjectNode().put("intent", intent).put("reply", "模型回应");
        expected.set("parameters", mapper.readTree(parameters));
        var envelope = mapper.createObjectNode();
        envelope.putArray("choices").addObject().putObject("message").put("content", expected.toString());
        upstream.expect(requestTo(DEEPSEEK_URL))
                .andExpect(jsonPath("$.messages[1].content").value(message))
                .andExpect(jsonPath("$.response_format.type").value("json_object"))
                .andRespond(withSuccess(envelope.toString(), MediaType.APPLICATION_JSON));

        mvc.perform(post("/api/agent/intent").contentType(MediaType.APPLICATION_JSON)
                        .content(mapper.createObjectNode().put("message", message).toString().getBytes(StandardCharsets.UTF_8)))
                .andExpect(status().isOk())
                .andExpect(content().json(expected.put("code", 200).toString()));
        upstream.verify();
    }

    @Test
    void rejectsReplacementQuestionMarksWithoutCallingModel() throws Exception {
        mvc.perform(post("/api/agent/intent").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"message\":\"??\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$.code").value(400))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$.message")
                        .value(containsString("UTF-8")));
        upstream.verify();
    }
}
