package org.example.backend.util;

import org.example.backend.security.JwtAuthenticationException;
import org.example.backend.security.JwtTokenService;
import org.springframework.stereotype.Component;

/**
 * Token 工具类 —— 支持从 Header/参数中提取 Token，
 * 并从 JWT 中解析出对应的用户 ID。
 * 保留该门面以便逐步迁移现有 Controller，不再读取 Redis token 键。
 */
@Component
public class TokenUtil {

    private final JwtTokenService jwtTokenService;

    public TokenUtil(JwtTokenService jwtTokenService) {
        this.jwtTokenService = jwtTokenService;
    }

    /**
     * 从请求头或请求参数中提取 Token
     * @param authorizationHeader 请求头中的 Authorization
     * @param tokenParam 请求参数中的 token
     * @return 提取出的 token 字符串
     */
    public String extractToken(String authorizationHeader, String tokenParam) {
        if (authorizationHeader != null && authorizationHeader.startsWith("Bearer ")) {
            return authorizationHeader.substring(7);
        }
        return tokenParam;
    }

    /**
     * 从 JWT 中解析 userId
     * @param token 登录后签发的 JWT
     * @return userId 或 null
     */
    public Long resolveUserIdFromToken(String token) {
        if (token == null || token.isEmpty())
            return null;

        try {
            return jwtTokenService.parseAccessToken(token).userId();
        } catch (JwtAuthenticationException | IllegalStateException exception) {
            return null;
        }
    }
}
