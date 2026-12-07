package org.example.backend.security;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

/** Creates and verifies short-lived, HS256-signed access tokens. */
@Service
public class JwtTokenService {
    private static final Base64.Encoder ENCODER = Base64.getUrlEncoder().withoutPadding();
    private static final Base64.Decoder DECODER = Base64.getUrlDecoder();
    private static final String ALGORITHM = "HmacSHA256";

    private final ObjectMapper objectMapper;
    private final String issuer;
    private final String secret;
    private final Duration expiration;

    public JwtTokenService(ObjectMapper objectMapper,
            @Value("${security.jwt.issuer:hospital-agent}") String issuer,
            @Value("${security.jwt.secret:}") String secret,
            @Value("${security.jwt.access-token-expiration:PT2H}") Duration expiration) {
        this.objectMapper = objectMapper;
        this.issuer = issuer;
        this.secret = secret;
        this.expiration = expiration;
    }

    public String createAccessToken(Long userId, String role) {
        validateSecret();
        if (userId == null || role == null || role.isBlank()) {
            throw new IllegalArgumentException("JWT requires a user id and role");
        }
        Instant now = Instant.now();
        Map<String, Object> claims = new LinkedHashMap<>();
        claims.put("sub", String.valueOf(userId));
        claims.put("role", role.toLowerCase());
        claims.put("iss", issuer);
        claims.put("iat", now.getEpochSecond());
        claims.put("exp", now.plus(expiration).getEpochSecond());
        claims.put("jti", UUID.randomUUID().toString());
        try {
            String header = encode(Map.of("alg", "HS256", "typ", "JWT"));
            String payload = encode(claims);
            String signingInput = header + "." + payload;
            return signingInput + "." + sign(signingInput);
        } catch (Exception exception) {
            throw new IllegalStateException("Unable to create JWT", exception);
        }
    }

    public JwtUser parseAccessToken(String token) {
        validateSecret();
        if (token == null || token.isBlank()) {
            throw new JwtAuthenticationException("Token is missing");
        }
        String[] parts = token.split("\\.", -1);
        if (parts.length != 3) {
            throw new JwtAuthenticationException("Token format is invalid");
        }
        try {
            Map<String, Object> header = decode(parts[0]);
            if (!"HS256".equals(header.get("alg")) || !"JWT".equals(header.get("typ"))) {
                throw new JwtAuthenticationException("Token algorithm is invalid");
            }
            byte[] expected = DECODER.decode(sign(parts[0] + "." + parts[1]));
            byte[] actual = DECODER.decode(parts[2]);
            if (!MessageDigest.isEqual(expected, actual)) {
                throw new JwtAuthenticationException("Token signature is invalid");
            }
            Map<String, Object> claims = decode(parts[1]);
            if (!issuer.equals(claims.get("iss"))) {
                throw new JwtAuthenticationException("Token issuer is invalid");
            }
            Object exp = claims.get("exp");
            if (!(exp instanceof Number) || Instant.now().getEpochSecond() >= ((Number) exp).longValue()) {
                throw new JwtAuthenticationException("Token has expired");
            }
            Long userId = Long.valueOf(String.valueOf(claims.get("sub")));
            String role = String.valueOf(claims.get("role")).toLowerCase();
            if (!role.matches("admin|doctor|patient")) {
                throw new JwtAuthenticationException("Token role is invalid");
            }
            return new JwtUser(userId, role);
        } catch (JwtAuthenticationException exception) {
            throw exception;
        } catch (Exception exception) {
            throw new JwtAuthenticationException("Token is invalid");
        }
    }

    private String encode(Map<String, Object> value) throws Exception {
        return ENCODER.encodeToString(objectMapper.writeValueAsBytes(value));
    }

    private Map<String, Object> decode(String value) throws Exception {
        return objectMapper.readValue(DECODER.decode(value), new TypeReference<>() { });
    }

    private String sign(String value) throws Exception {
        Mac mac = Mac.getInstance(ALGORITHM);
        mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), ALGORITHM));
        return ENCODER.encodeToString(mac.doFinal(value.getBytes(StandardCharsets.UTF_8)));
    }

    private void validateSecret() {
        if (secret == null || secret.length() < 32) {
            throw new IllegalStateException("JWT_SECRET must be configured with at least 32 characters");
        }
    }
}
