package org.example.hospitalagent.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "agent")
/** 绑定 Agent 运行配置，例如医院后端基础地址。 */
public class AgentProperties {
    private String hospitalBaseUrl = "https://localhost:8443";
    private String deepseekApiUrl = "https://api.deepseek.com/chat/completions";
    private String deepseekModel = "deepseek-flash";
    private String deepseekApiKey = "";

    /** 返回医院后端基础 URL。 */
    public String getHospitalBaseUrl() {
        return hospitalBaseUrl;
    }

    /** 设置医院后端基础 URL。 */
    public void setHospitalBaseUrl(String hospitalBaseUrl) {
        this.hospitalBaseUrl = hospitalBaseUrl;
    }
    public String getDeepseekApiUrl() { return deepseekApiUrl; }
    public void setDeepseekApiUrl(String value) { this.deepseekApiUrl = value; }
    public String getDeepseekModel() { return deepseekModel; }
    public void setDeepseekModel(String value) { this.deepseekModel = value; }
    public String getDeepseekApiKey() { return deepseekApiKey; }
    public void setDeepseekApiKey(String value) { this.deepseekApiKey = value; }

    /**代理配置*/
    private HttpProxy httpProxy = new HttpProxy();

    public HttpProxy getHttpProxy() {
        return httpProxy;
    }

    public void setHttpProxy(HttpProxy httpProxy) {
        this.httpProxy = httpProxy;
    }

    public static class HttpProxy {
        private boolean enabled;
        private String host;
        private int port;

        public boolean isEnabled() {
            return enabled;
        }

        public void setEnabled(boolean enabled) {
            this.enabled = enabled;
        }

        public String getHost() {
            return host;
        }

        public void setHost(String host) {
            this.host = host;
        }

        public int getPort() {
            return port;
        }

        public void setPort(int port) {
            this.port = port;
        }
    }
}
