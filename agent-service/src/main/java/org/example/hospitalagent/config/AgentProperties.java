package org.example.hospitalagent.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "agent")
public class AgentProperties {
    private String hospitalBaseUrl = "https://localhost:8443";

    public String getHospitalBaseUrl() {
        return hospitalBaseUrl;
    }

    public void setHospitalBaseUrl(String hospitalBaseUrl) {
        this.hospitalBaseUrl = hospitalBaseUrl;
    }
}
