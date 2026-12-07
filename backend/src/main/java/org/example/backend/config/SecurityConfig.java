package org.example.backend.config;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.example.backend.security.JwtAuthenticationFilter;
import org.springframework.web.servlet.config.annotation.CorsRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

import static org.springframework.security.config.Customizer.withDefaults;

@Configuration
public class SecurityConfig {
    private final JwtAuthenticationFilter jwtAuthenticationFilter;

    public SecurityConfig(JwtAuthenticationFilter jwtAuthenticationFilter) {
        this.jwtAuthenticationFilter = jwtAuthenticationFilter;
    }

    @Bean
    public SecurityFilterChain securityFilterChain(HttpSecurity http) throws Exception {
        http
                .cors(withDefaults())
                .csrf(AbstractHttpConfigurer::disable)
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .authorizeHttpRequests(auth -> auth
                        .requestMatchers(HttpMethod.OPTIONS, "/**").permitAll()
                        .requestMatchers(
                                "/api/auth/**",
                                "/api/captcha/**",
                                "/api/user/sendPasswordResetCode",
                                "/api/user/verifyEmailCode",
                                "/api/user/resetPassword",
                                "/public/**",
                                "/error")
                        .permitAll()
                        // Public catalogue data needed before a patient logs in.
                        .requestMatchers("/api/departments/available", "/api/departments/all", "/api/departments/{id}",
                                "/api/doctor/list", "/api/doctor/{id}", "/api/doctor/doctorId/{id}",
                                "/api/doctor/dept/{deptId}", "/api/rooms/**", "/api/fee/type_amount",
                                "/api/patient/schedules/**", "/api/patient/appointment/available-schedules/**",
                                "/api/patient/appointment/all-schedules/**", "/api/patient/search")
                        .permitAll()
                        .requestMatchers("/api/admin/**", "/api/statistics/**", "/api/logs/**")
                        .hasRole("ADMIN")
                        .requestMatchers("/api/doctor/schedules/**", "/api/doctor/patient/**",
                                "/api/doctor/medical-record/**")
                        .hasRole("DOCTOR")
                        .requestMatchers("/api/patient/**", "/api/waitlist/**", "/api/notifications/**")
                        .hasRole("PATIENT")
                        .requestMatchers("/api/verifications/review", "/api/verifications/pending",
                                "/api/verifications/list")
                        .hasRole("ADMIN")
                        .requestMatchers("/api/verifications/**", "/api/consultation/**", "/api/chat/**")
                        .authenticated()
                        .anyRequest().authenticated())
                .formLogin(AbstractHttpConfigurer::disable)
                .httpBasic(AbstractHttpConfigurer::disable)
                .exceptionHandling(exceptions -> exceptions
                        .authenticationEntryPoint((request, response, exception) -> {
                            response.setStatus(401);
                            response.setContentType(MediaType.APPLICATION_JSON_VALUE);
                            response.setCharacterEncoding("UTF-8");
                            response.getWriter().write("{\"code\":401,\"message\":\"请先登录\",\"data\":null}");
                        })
                        .accessDeniedHandler((request, response, exception) -> {
                            response.setStatus(403);
                            response.setContentType(MediaType.APPLICATION_JSON_VALUE);
                            response.setCharacterEncoding("UTF-8");
                            response.getWriter().write("{\"code\":403,\"message\":\"无权访问该资源\",\"data\":null}");
                        }))
                .addFilterBefore(jwtAuthenticationFilter, UsernamePasswordAuthenticationFilter.class);

        return http.build();
    }

    @Bean
    public PasswordEncoder passwordEncoder() {
        return new BCryptPasswordEncoder();
    }

    // ✅ CORS 正确写法（支持 HTTPS + 局域网访问）
    @Bean
    public WebMvcConfigurer corsConfigurer() {
        return new WebMvcConfigurer() {
            @Override
            public void addCorsMappings(CorsRegistry registry) {
                registry.addMapping("/**")
                        // 使用 allowedOriginPatterns 支持通配符，允许所有局域网 IP
                        .allowedOriginPatterns(
                                "https://localhost:*",
                                "https://127.0.0.1:*",
                                "https://10.*.*.*:*", // 局域网 10.x.x.x
                                "https://192.168.*.*:*", // 局域网 192.168.x.x
                                "https://172.16.*.*:*", // 局域网 172.16.x.x - 172.31.x.x
                                "http://localhost:*", // 开发环境可能用 HTTP
                                "http://127.0.0.1:*")
                        .allowedMethods("*")
                        .allowedHeaders("*")
                        .allowCredentials(true);
            }
        };
    }
}
