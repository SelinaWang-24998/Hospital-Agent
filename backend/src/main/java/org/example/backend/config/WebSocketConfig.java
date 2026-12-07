package org.example.backend.config;

/**
 * Real-time doctor/patient chat is intentionally disabled for the current
 * Hospital-Agent milestone. The legacy handler and data model are retained,
 * but no unauthenticated /ws/chat endpoint is registered.
 */
public final class WebSocketConfig {
    private WebSocketConfig() {
    }
}
