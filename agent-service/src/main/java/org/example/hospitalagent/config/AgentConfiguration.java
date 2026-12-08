package org.example.hospitalagent.config;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.client.RestClient;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import java.net.http.HttpClient;
import java.time.Duration;

@Configuration
@EnableConfigurationProperties(AgentProperties.class)
/** 集中配置 Agent 调用医院后端所需的 HTTP 客户端。 */
public class AgentConfiguration {
    /** 创建带基础地址和超时配置的医院 RestClient。 */
    @Bean
    RestClient hospitalRestClient(RestClient.Builder builder, AgentProperties properties) {
        var factory = new JdkClientHttpRequestFactory(HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(5)).followRedirects(HttpClient.Redirect.NEVER).build());
        factory.setReadTimeout(Duration.ofSeconds(15));
        return builder.baseUrl(properties.getHospitalBaseUrl()).requestFactory(factory).build();
    }
}
