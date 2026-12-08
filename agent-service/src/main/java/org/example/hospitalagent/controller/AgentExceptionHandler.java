package org.example.hospitalagent.controller;

import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClientResponseException;
import org.springframework.web.client.RestClientException;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.bind.MissingServletRequestParameterException;
import java.net.http.HttpTimeoutException;
import java.net.SocketTimeoutException;
import java.util.Map;

@RestControllerAdvice
/** 统一把参数、医院上游和网络异常转换为 Agent API 错误响应。 */
public class AgentExceptionHandler {
    /** 处理工具主动返回的业务状态错误。 */
    @ExceptionHandler(ResponseStatusException.class)
    public ResponseEntity<?> rejected(ResponseStatusException e) {
        return error(e.getStatusCode().value(), e.getReason());
    }
    /** 处理缺少参数或参数类型错误。 */
    @ExceptionHandler({MethodArgumentTypeMismatchException.class, MissingServletRequestParameterException.class})
    public ResponseEntity<?> invalid(Exception e) { return error(400, "查询参数缺失或格式错误"); }

    /** 映射医院后端返回的 HTTP 错误。 */
    @ExceptionHandler(RestClientResponseException.class)
    public ResponseEntity<?> upstream(RestClientResponseException e) {
        int code = e.getStatusCode().value();
        return switch (code) {
            case 401 -> error(401, "医院登录凭证无效或已过期，请重新登录");
            case 403 -> error(403, "当前用户无权访问该医院资源");
            case 400 -> error(400, "医院接口拒绝查询参数");
            case 404 -> error(404, "医院资源不存在");
            case 429 -> error(429, "医院接口请求过于频繁，请稍后重试");
            default -> error(502, "医院接口暂时不可用");
        };
    }
    /** 区分上游超时和连接、证书等不可用错误。 */
    @ExceptionHandler(ResourceAccessException.class)
    public ResponseEntity<?> unavailable(ResourceAccessException e) {
        for (Throwable cause = e; cause != null; cause = cause.getCause()) {
            if (cause instanceof HttpTimeoutException || cause instanceof SocketTimeoutException) {
                return error(504, "医院接口响应超时，请稍后重试");
            }
        }
        return error(502, "无法连接医院接口，请检查后端服务和证书信任配置");
    }
    /** 处理其他 HTTP 客户端异常。 */
    @ExceptionHandler(RestClientException.class)
    public ResponseEntity<?> malformed(RestClientException e) { return error(502, "医院接口响应无法解析"); }
    /** 构造统一格式的错误响应。 */
    private ResponseEntity<?> error(int status, String message) {
        return ResponseEntity.status(status).body(Map.of("code", status, "message", message));
    }
}
