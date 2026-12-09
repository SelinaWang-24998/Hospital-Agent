package org.example.hospitalagent.config;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.client.RestClient;
import org.springframework.http.client.JdkClientHttpRequestFactory;

import java.net.InetSocketAddress;
import java.net.ProxySelector;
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

    /** 创建访问 DeepSeek 的客户端；代理仅作用于外部 LLM 请求。 */
    @Bean
    RestClient deepSeekRestClient(RestClient.Builder builder, AgentProperties properties) {
        var httpClientBuilder = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(5))
                .followRedirects(HttpClient.Redirect.NEVER);

        var proxy = properties.getHttpProxy();

        if (proxy != null && proxy.isEnabled()
                && proxy.getHost() != null
                && !proxy.getHost().isBlank()
                && proxy.getPort() > 0) {

            httpClientBuilder.proxy(
                    ProxySelector.of(
                            new InetSocketAddress(
                                    proxy.getHost(),
                                    proxy.getPort()
                            )
                    )
            );
        }

        var factory = new JdkClientHttpRequestFactory(httpClientBuilder.build());
        factory.setReadTimeout(Duration.ofSeconds(30));
        return builder.requestFactory(factory).build();
    }
}
