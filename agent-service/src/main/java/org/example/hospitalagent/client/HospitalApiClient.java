package org.example.hospitalagent.client;

import org.springframework.http.HttpHeaders;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

/**
 * The only boundary through which the Agent talks to the hospital system.
 * This client deliberately accepts and forwards the current user's JWT;
 * it never stores an administrator token and never accesses hospital DB/Redis.
 */
@Component
public class HospitalApiClient {
    private final RestClient restClient;

    public HospitalApiClient(RestClient hospitalRestClient) {
        this.restClient = hospitalRestClient;
    }

    public String queryDepartments(String userAuthorization) {
        return restClient.get()
                .uri("/api/departments/all")
                .header(HttpHeaders.AUTHORIZATION, userAuthorization)
                .retrieve()
                .body(String.class);
    }
}
