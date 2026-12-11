package org.example.backend.controller;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import org.example.backend.security.JwtUser;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import java.time.Instant;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** Stores completed Agent turns for the authenticated patient. */
@RestController
@RequestMapping("/api/patient/agent-history")
public class PatientAgentHistoryController {
    private static final int PAGE_SIZE = 30;
    private final JdbcTemplate jdbc;

    public PatientAgentHistoryController(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /** Fetch newest turns first in SQL, then return each page in chat order. */
    @GetMapping
    public ResponseEntity<HistoryPage> list(@AuthenticationPrincipal JwtUser user,
                                            @RequestParam(required = false) Long before) {
        if (before != null && before <= 0) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "历史记录分页参数无效");
        long cursor = before == null ? Long.MAX_VALUE : before;
        var rows = new ArrayList<>(jdbc.query("""
                SELECT id, question, reply, created_at FROM agent_chat_history
                WHERE user_id = ? AND id < ?
                ORDER BY id DESC LIMIT ?
                """, (rs, index) -> new Turn(rs.getLong("id"), rs.getString("question"), rs.getString("reply"),
                        rs.getTimestamp("created_at").toInstant()), user.userId(), cursor, PAGE_SIZE + 1));
        Long nextBefore = null;
        if (rows.size() > PAGE_SIZE) {
            rows.remove(PAGE_SIZE);
            nextBefore = rows.get(PAGE_SIZE - 1).id();
        }
        Collections.reverse(rows);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(new HistoryPage(rows, nextBefore));
    }

    /** Save both sides of a turn together using the JWT identity. */
    @PostMapping
    public ResponseEntity<SavedTurn> append(@AuthenticationPrincipal JwtUser user, @Valid @RequestBody NewTurn turn) {
        var key = new GeneratedKeyHolder();
        jdbc.update(connection -> {
            var statement = connection.prepareStatement(
                    "INSERT INTO agent_chat_history (user_id, question, reply) VALUES (?, ?, ?)",
                    Statement.RETURN_GENERATED_KEYS);
            statement.setLong(1, user.userId());
            statement.setString(2, turn.question());
            statement.setString(3, turn.reply());
            return statement;
        }, key);
        return ResponseEntity.status(HttpStatus.CREATED).body(new SavedTurn(key.getKey().longValue()));
    }

    public record NewTurn(@NotBlank String question, @NotBlank String reply) {}
    public record SavedTurn(long id) {}
    public record Turn(long id, String question, String reply, Instant createdAt) {}
    public record HistoryPage(List<Turn> turns, Long nextBefore) {}
}
