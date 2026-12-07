package org.example.hospitalagent.config;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.client.RestClient;

@Configuration
@EnableConfigurationProperties(AgentProperties.class)
public class AgentConfiguration {
    @Bean
    RestClient hospitalRestClient(RestClient.Builder builder, AgentProperties properties) {
        return builder.baseUrl(properties.getHospitalBaseUrl()).build();
    }
}
