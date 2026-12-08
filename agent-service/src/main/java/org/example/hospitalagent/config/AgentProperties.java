package org.example.hospitalagent.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "agent")
/* 绑定 Agent 运行配置，例如医院后端基础地址。 */
public class AgentProperties {
    private String hospitalBaseUrl = "https://localhost:8443";

    /** 返回医院后端基础 URL。 */
    public String getHospitalBaseUrl() {
        return hospitalBaseUrl;
    }

    /** 设置医院后端基础 URL。 */
    public void setHospitalBaseUrl(String hospitalBaseUrl) {
        this.hospitalBaseUrl = hospitalBaseUrl;
    }
}
