package com.hedge.api.device;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.hedge.device.DeviceService;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.stream.Stream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.mysql.MySQLContainer;

// local 프로필이라 요청하는 사용자는 항상 1번
@Testcontainers
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("local")
class DeviceApiTest {

    @Container
    @ServiceConnection
    static final MySQLContainer MYSQL = new MySQLContainer("mysql:8.4");

    @Autowired
    MockMvc mockMvc;

    @Autowired
    JdbcTemplate jdbcTemplate;

    @Autowired
    DeviceService deviceService;

    @Test
    @DisplayName("같은 installId로 다시 등록하면 ID는 그대로이고 푸시 토큰만 바뀜")
    void registersSameDeviceOnce() throws Exception {
        UUID installId = UUID.randomUUID();

        register(installId, "\"token-old\"").andExpect(status().isOk());
        Long deviceId = deviceId(1L, installId);

        register(installId, "\"token-new\"").andExpect(jsonPath("$.deviceId").value(deviceId));
        assertThat(pushToken(deviceId)).isEqualTo("token-new");

        // 알림 권한을 끄면 앱이 null을 보냄
        register(installId, "null").andExpect(jsonPath("$.deviceId").value(deviceId));
        assertThat(pushToken(deviceId)).isNull();
    }

    @Test
    @DisplayName("다른 사용자의 기기에 있던 푸시 토큰은 그쪽에서 지움")
    void movesPushTokenFromOtherUser() throws Exception {
        jdbcTemplate.update("""
            INSERT INTO users (id, email, password_hash, created_at, updated_at)
            VALUES (2, 'other@hedge.test', '!', UTC_TIMESTAMP(6), UTC_TIMESTAMP(6))
            """);
        UUID installId = UUID.randomUUID();
        Long otherDeviceId = deviceService.register(2L, installId, "token-shared");

        register(installId, "\"token-shared\"").andExpect(status().isOk());

        Long deviceId = deviceId(1L, installId);
        assertThat(deviceId).isNotEqualTo(otherDeviceId);
        assertThat(pushToken(deviceId)).isEqualTo("token-shared");
        assertThat(pushToken(otherDeviceId)).isNull();
    }

    @Test
    @DisplayName("같은 등록이 동시에 여러 번 와도 기기는 하나")
    void registersOnceConcurrently() throws Exception {
        UUID installId = UUID.randomUUID();
        Callable<Long> register = () -> deviceService.register(1L, installId, "token-concurrent");

        try (ExecutorService executor = Executors.newFixedThreadPool(8)) {
            List<Future<Long>> results = executor.invokeAll(Stream.generate(() -> register).limit(8).toList());
            for (Future<Long> result : results) {
                assertThat(result.get()).isEqualTo(deviceId(1L, installId));
            }
        }
    }

    @Test
    @DisplayName("서로 다른 기기가 같은 푸시 토큰을 동시에 등록해도 모두 성공하고 토큰은 한 기기에만 남음")
    void sharesPushTokenConcurrently() throws Exception {
        try (ExecutorService executor = Executors.newFixedThreadPool(2)) {
            for (int i = 0; i < 20; i++) {
                String token = "token-race-" + i;
                Callable<Long> register = () -> deviceService.register(1L, UUID.randomUUID(), token);
                for (Future<Long> result : executor.invokeAll(List.of(register, register))) {
                    assertThat(result.get()).isNotNull();
                }
                assertThat(jdbcTemplate.queryForObject(
                    "SELECT COUNT(*) FROM devices WHERE push_token = ?", Integer.class, token)).isEqualTo(1);
            }
        }
    }

    @Test
    @DisplayName("알림을 해제하면 푸시 토큰만 지워지고, 다시 해제해도 성공함")
    void removesPushToken() throws Exception {
        UUID installId = UUID.randomUUID();
        register(installId, "\"token-logout\"").andExpect(status().isOk());
        Long deviceId = deviceId(1L, installId);

        for (int i = 0; i < 2; i++) {
            mockMvc.perform(delete("/api/devices/{id}/push-token", deviceId)).andExpect(status().isNoContent());
            assertThat(pushToken(deviceId)).isNull();
        }
        register(installId, "\"token-logout\"").andExpect(jsonPath("$.deviceId").value(deviceId));
    }

    @Test
    @DisplayName("없는 기기와 다른 사용자의 기기는 404이고, 그 기기의 푸시 토큰은 그대로임")
    void keepsPushTokenOfOtherUser() throws Exception {
        jdbcTemplate.update("""
            INSERT INTO users (id, email, password_hash, created_at, updated_at)
            VALUES (3, 'owner@hedge.test', '!', UTC_TIMESTAMP(6), UTC_TIMESTAMP(6))
            """);
        Long otherDeviceId = deviceService.register(3L, UUID.randomUUID(), "token-owner");

        for (Long deviceId : List.of(otherDeviceId, 999_999L)) {
            mockMvc.perform(delete("/api/devices/{id}/push-token", deviceId)).andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("COMMON_NOT_FOUND"));
        }
        assertThat(pushToken(otherDeviceId)).isEqualTo("token-owner");
    }

    @Test
    @DisplayName("installId가 UUID가 아니거나 없고, 푸시 토큰이 비었거나 길면 공통 형식의 400")
    void rejectsInvalidInput() throws Exception {
        String tooLong = "가".repeat(256);
        for (String body : List.of(
            "{\"installId\":\"not-uuid\"}",
            "{}",
            "{\"installId\":\"%s\",\"pushToken\":\"\"}".formatted(UUID.randomUUID()),
            "{\"installId\":\"%s\",\"pushToken\":\"%s\"}".formatted(UUID.randomUUID(), tooLong))) {
            send(body).andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("COMMON_INVALID_INPUT"));
        }
    }

    @Test
    @DisplayName("local 프로필에는 테스트 기기 1번이 있음")
    void hasLocalDevice() {
        assertThat(jdbcTemplate.queryForObject("SELECT user_id FROM devices WHERE id = 1", Long.class)).isEqualTo(1L);
    }

    private ResultActions register(UUID installId, String pushTokenJson) throws Exception {
        return send("{\"installId\":\"%s\",\"pushToken\":%s}".formatted(installId, pushTokenJson));
    }

    private ResultActions send(String body) throws Exception {
        return mockMvc.perform(
            put("/api/devices")
                .contentType(MediaType.APPLICATION_JSON).content(body));
    }

    private Long deviceId(Long userId, UUID installId) {
        return jdbcTemplate.queryForObject(
            "SELECT id FROM devices WHERE user_id = ? AND install_id = ?", Long.class, userId, installId.toString());
    }

    private String pushToken(Long deviceId) {
        return jdbcTemplate.queryForObject("SELECT push_token FROM devices WHERE id = ?", String.class, deviceId);
    }
}
