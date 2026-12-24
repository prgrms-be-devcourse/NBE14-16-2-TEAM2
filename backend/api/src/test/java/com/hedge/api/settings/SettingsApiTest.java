package com.hedge.api.settings;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.hedge.api.security.TokenIssuer;
import com.hedge.user.User;
import com.hedge.user.UserRepository;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.json.JsonCompareMode;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.mysql.MySQLContainer;

@Testcontainers
@SpringBootTest
@AutoConfigureMockMvc
class SettingsApiTest {

    private static final String DEFAULTS = settings("true", "\"08:00\"", "true");

    @Container
    @ServiceConnection
    static final MySQLContainer MYSQL = new MySQLContainer("mysql:8.4");

    @Autowired
    MockMvc mockMvc;

    @Autowired
    JdbcTemplate jdbcTemplate;

    @Autowired
    UserRepository userRepository;

    @Autowired
    TokenIssuer tokenIssuer;

    @Test
    @DisplayName("가입하면 기본값으로 시작하고, 바꾼 값은 자기 계정에만 저장됨")
    void changesOwnSettings() throws Exception {
        Long userId = newUser();
        Long otherId = newUser();
        read(userId).andExpect(status().isOk()).andExpect(content().json(DEFAULTS, JsonCompareMode.STRICT));

        String changed = settings("false", "\"07:30\"", "false");
        change(userId, changed).andExpect(status().isOk()).andExpect(content().json(changed, JsonCompareMode.STRICT));

        read(userId).andExpect(content().json(changed, JsonCompareMode.STRICT));
        read(otherId).andExpect(content().json(DEFAULTS, JsonCompareMode.STRICT));
        // 한국 시간 그대로 저장. DB 접속 시간대(UTC)로 바뀌면 안 됨
        assertThat(jdbcTemplate.queryForObject(
            "SELECT CAST(briefing_time AS CHAR) FROM users WHERE id = ?", String.class, userId)).isEqualTo("07:30:00");
    }

    @Test
    @DisplayName("SQL로 넣은 사용자의 기본값도 가입한 사용자와 같음")
    void readsDatabaseDefaults() throws Exception {
        String email = UUID.randomUUID() + "@hedge.test";
        jdbcTemplate.update("""
            INSERT INTO users (email, password_hash, created_at, updated_at)
            VALUES (?, '!', UTC_TIMESTAMP(6), UTC_TIMESTAMP(6))
            """, email);

        read(userRepository.findByEmail(email).orElseThrow().getId())
            .andExpect(content().json(DEFAULTS, JsonCompareMode.STRICT));
    }

    @Test
    @DisplayName("브리핑 시각은 07:00부터 21:59까지만 되고, 빠진 값이 있으면 400")
    void rejectsInvalidInput() throws Exception {
        Long userId = newUser();
        for (String time : List.of("07:00", "21:59")) {
            change(userId, settings("true", "\"" + time + "\"", "true")).andExpect(status().isOk());
        }
        for (String time : List.of("\"06:59\"", "\"22:00\"", "\"00:00\"", "\"7:30\"", "\"08:00:30\"", "\"08:60\"",
            "\"\"", "null")) {
            change(userId, settings("true", time, "true")).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("COMMON_INVALID_INPUT"))
                .andExpect(jsonPath("$.errors[0].field").value("briefingTime"));
        }
        change(userId, settings("null", "\"08:00\"", "true")).andExpect(status().isBadRequest());
        change(userId, settings("true", "\"08:00\"", "null")).andExpect(status().isBadRequest());

        read(userId).andExpect(jsonPath("$.briefingTime").value("21:59"));
    }

    @Test
    @DisplayName("토큰이 없거나 계정이 없으면 401")
    void rejectsUnknownUser() throws Exception {
        mockMvc.perform(get("/api/settings")).andExpect(status().isUnauthorized());
        read(999_999L).andExpect(status().isUnauthorized())
            .andExpect(jsonPath("$.code").value("COMMON_UNAUTHORIZED"));
    }

    private Long newUser() {
        return userRepository.save(new User(UUID.randomUUID() + "@hedge.test", "!")).getId();
    }

    private ResultActions read(Long userId) throws Exception {
        return mockMvc.perform(get("/api/settings").header("Authorization", "Bearer " + tokenIssuer.issue(userId)));
    }

    private ResultActions change(Long userId, String body) throws Exception {
        return mockMvc.perform(put("/api/settings").header("Authorization", "Bearer " + tokenIssuer.issue(userId))
            .contentType(MediaType.APPLICATION_JSON).content(body));
    }

    private static String settings(String briefingEnabled, String briefingTime, String suggestionEnabled) {
        return "{\"briefingEnabled\":%s,\"briefingTime\":%s,\"suggestionEnabled\":%s}"
            .formatted(briefingEnabled, briefingTime, suggestionEnabled);
    }
}
