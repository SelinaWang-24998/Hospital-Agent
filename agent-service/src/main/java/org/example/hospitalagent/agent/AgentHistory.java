package org.example.hospitalagent.agent;

import org.example.hospitalagent.client.HospitalApiClient;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpMethod;
import org.springframework.stereotype.Service;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.RestClientException;

import java.util.Map;

/** Saves only completed question and answer text through the hospital's authenticated API. */
@Service
public class AgentHistory {
    private static final Logger LOG = LoggerFactory.getLogger(AgentHistory.class);
    private final HospitalApiClient hospital;

    public AgentHistory(HospitalApiClient hospital) {
        this.hospital = hospital;
    }

    /** Returns the recorded turn ID or a status the UI can show alongside the answer. */
    public SaveResult save(String question, String reply, String authorization) {
        if (authorization == null || !authorization.startsWith("Bearer ") || authorization.substring(7).isBlank()) {
            return new SaveResult(null, false);
        }
        try {
            var saved = hospital.request(HttpMethod.POST, "/api/patient/agent-history", Map.of(),
                    Map.of("question", question, "reply", reply), authorization);
            long id = saved == null ? 0 : saved.path("id").asLong();
            return id > 0 ? new SaveResult(id, false) : new SaveResult(null, true);
        } catch (HttpClientErrorException.Forbidden e) {
            // The hospital reserves history for patient accounts.
            return new SaveResult(null, false);
        } catch (RestClientException e) {
            LOG.warn("Agent 历史记录保存失败，异常类型 {}", e.getClass().getSimpleName());
            return new SaveResult(null, true);
        }
    }

    public record SaveResult(Long id, boolean unavailable) {}
}
