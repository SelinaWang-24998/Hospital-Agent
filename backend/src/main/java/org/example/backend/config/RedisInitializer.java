package org.example.backend.config;

/**
 * Legacy marker retained for source compatibility. Fixed Redis authentication
 * tokens are intentionally no longer seeded; every access token must be
 * created by a successful login.
 */
public final class RedisInitializer {
    private RedisInitializer() {
    }
}
