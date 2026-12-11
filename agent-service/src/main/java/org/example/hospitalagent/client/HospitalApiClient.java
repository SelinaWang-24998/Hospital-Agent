package org.example.hospitalagent.client;

import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import com.fasterxml.jackson.databind.JsonNode;
import java.util.Map;
import org.springframework.web.util.UriComponentsBuilder;

/**
 * The only boundary through which the Agent talks to the hospital system.
 * This client deliberately accepts and forwards the current user's JWT;
 * it never stores an administrator token and never accesses hospital DB/Redis.
 */
@Component
public class HospitalApiClient {
    private final RestClient restClient;

    /** 接收 Spring 配置好的医院 HTTP 客户端。 */
    public HospitalApiClient(RestClient hospitalRestClient) {
        this.restClient = hospitalRestClient;
    }

    /** 兼容性探针：调用医院科室接口并返回原始响应文本。 */
    public String queryDepartments(String userAuthorization) {
        return restClient.get()
                .uri("/api/departments/all")
                .header(HttpHeaders.AUTHORIZATION, userAuthorization)
                .retrieve()
                .body(String.class);
    }

    /** 按固定工具提供的路径和参数发起 GET 请求，并转发当前用户 JWT。 */
    public JsonNode get(String path, Map<String, ?> parameters, String authorization) {
        return request(HttpMethod.GET, path, parameters, null, authorization);
    }

    /** 发起由业务工具指定的医院请求，统一编码查询参数并透传凭证。 */
    public JsonNode request(HttpMethod method, String path, Map<String, ?> parameters,
                            Map<String, ?> body, String authorization) {
        var uri = UriComponentsBuilder.fromPath(path);
        parameters.keySet().forEach(key -> uri.queryParam(key, "{" + key + "}"));
        var request = restClient.method(method).uri(uri.build().toUriString(), parameters)
                .headers(headers -> {
                    if (authorization != null) headers.set(HttpHeaders.AUTHORIZATION, authorization);
                });
        if (body != null) request.contentType(MediaType.APPLICATION_JSON).body(body);
        return request.retrieve().body(JsonNode.class);
    }

    /** 提交已确认的排班，仅由医院通过当前凭证确定患者身份。 */
    public JsonNode createAppointment(int scheduleId, JsonNode expected, String authorization) {
        return restClient.post().uri("/api/patient/appointment/create")
                .header(HttpHeaders.AUTHORIZATION, authorization)
                .body(Map.of("scheduleId", scheduleId, "expectedSchedule", expected))
                .retrieve().body(JsonNode.class);
    }
}
