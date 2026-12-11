package org.example.backend;

import org.example.backend.config.SecurityConfig;
import org.example.backend.config.FileStorageProperties;
import org.example.backend.controller.PatientAgentHistoryController;
import org.example.backend.controller.PatientAgentHistoryController.Turn;
import org.example.backend.security.JwtAuthenticationFilter;
import org.example.backend.security.JwtTokenService;
import org.example.backend.security.JwtUser;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.PreparedStatementCreator;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.Statement;
import java.time.Instant;
import java.util.Map;
import java.util.stream.IntStream;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** Verifies patient authorization and binds both SQL operations to the authenticated account. */
@WebMvcTest(PatientAgentHistoryController.class)
@Import({SecurityConfig.class, JwtAuthenticationFilter.class, FileStorageProperties.class})
class PatientAgentHistoryHttpTest {
    private static final String PATH = "/api/patient/agent-history";

    @Autowired MockMvc mvc;
    @MockitoBean JwtTokenService tokens;
    @MockitoBean JdbcTemplate jdbc;

    @Test void historyIsPrivateToPatients() throws Exception {
        when(tokens.parseAccessToken("doctor")).thenReturn(new JwtUser(10L, "doctor"));
        mvc.perform(get(PATH)).andExpect(status().isUnauthorized());
        mvc.perform(get(PATH).header("Authorization", "Bearer doctor")).andExpect(status().isForbidden());
        verifyNoInteractions(jdbc);
    }

    @Test void historyUsesCurrentAccountAndReturnsChronologicalPageWithCursor() throws Exception {
        when(tokens.parseAccessToken("patient")).thenReturn(new JwtUser(42L, "patient"));
        var turns = IntStream.range(0, 31)
                .mapToObj(index -> new Turn(50L - index, "question", "reply", Instant.EPOCH)).toList();
        when(jdbc.query(contains("WHERE user_id = ? AND id < ?"), org.mockito.ArgumentMatchers.<RowMapper<Turn>>any(),
                eq(42L), eq(51L), eq(31))).thenReturn(turns);
        mvc.perform(get(PATH).header("Authorization", "Bearer patient").param("before", "51").param("userId", "99"))
                .andExpect(status().isOk()).andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.turns.length()").value(30))
                .andExpect(jsonPath("$.turns[0].id").value(21))
                .andExpect(jsonPath("$.turns[29].id").value(50))
                .andExpect(jsonPath("$.nextBefore").value(21));
    }

    @Test void appendsOnlyToTheAuthenticatedAccount() throws Exception {
        when(tokens.parseAccessToken("patient")).thenReturn(new JwtUser(42L, "patient"));
        var connection = mock(Connection.class);
        var statement = mock(PreparedStatement.class);
        when(connection.prepareStatement(contains("INSERT INTO agent_chat_history"), eq(Statement.RETURN_GENERATED_KEYS)))
                .thenReturn(statement);
        when(jdbc.update(any(PreparedStatementCreator.class), any(KeyHolder.class))).thenAnswer(call -> {
            call.<PreparedStatementCreator>getArgument(0).createPreparedStatement(connection);
            call.<KeyHolder>getArgument(1).getKeyList().add(Map.of("id", 7L));
            return 1;
        });
        mvc.perform(post(PATH).header("Authorization", "Bearer patient").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"userId\":99,\"question\":\"问题\",\"reply\":\"回复\"}"))
                .andExpect(status().isCreated()).andExpect(jsonPath("$.id").value(7));
        verify(statement).setLong(1, 42L);
        verify(statement).setString(2, "问题");
        verify(statement).setString(3, "回复");
    }
}
