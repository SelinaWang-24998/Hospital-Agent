package org.example.backend.security;

/** Raised when a bearer token is missing, expired, malformed, or untrusted. */
public class JwtAuthenticationException extends RuntimeException {
    public JwtAuthenticationException(String message) {
        super(message);
    }
}
