package org.example.backend.security;

/** Minimal identity retained in the Spring Security context. */
public record JwtUser(Long userId, String role) {
}
