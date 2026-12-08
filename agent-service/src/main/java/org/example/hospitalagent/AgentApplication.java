package org.example.hospitalagent;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

@SpringBootApplication
/** Agent 服务启动入口。 */
public class AgentApplication {
    /** 启动 Spring Boot 容器和 Agent HTTP 服务。 */
    public static void main(String[] args) {
        SpringApplication.run(AgentApplication.class, args);
    }
}
