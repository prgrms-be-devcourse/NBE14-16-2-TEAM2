package com.hedge.api.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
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
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.JwsHeader;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtClaimsSet;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.security.oauth2.jwt.JwtEncoderParameters;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.mysql.MySQLContainer;

// 배포 환경과 같은 기본 프로필
@Testcontainers
@SpringBootTest
@AutoConfigureMockMvc
class AuthApiTest {

    private static final String PASSWORD = "hedge-1234!";

    @Container
    @ServiceConnection
    static final MySQLContainer MYSQL = new MySQLContainer("mysql:8.4");

    @Autowired
    MockMvc mockMvc;

    @Autowired
    JdbcTemplate jdbcTemplate;

    @Autowired
    JwtEncoder jwtEncoder;

    @Autowired
    JwtDecoder jwtDecoder;

    @Test
    @DisplayName("가입하고 로그인하면 받은 토큰으로 자기 계정의 요청을 보낼 수 있음")
    void signsUpAndLogsIn() throws Exception {
        String email = newEmail();
        Number userId = JsonPath.read(signUp(email, PASSWORD)
            .andExpect(status().isCreated())
            .andExpect(jsonPath("$.email").value(email))
            .andReturn().getResponse().getContentAsString(), "$.id");
        assertThat(jdbcTemplate.queryForObject(
            "SELECT password_hash FROM users WHERE id = ?", String.class, userId)).startsWith("$2");

        String token = token(email);
        Jwt jwt = jwtDecoder.decode(token);
        assertThat(jwt.getExpiresAt()).isCloseTo(
            Instant.now().plus(Duration.ofDays(7)), within(1, ChronoUnit.MINUTES));

        UUID installId = UUID.randomUUID();
        registerDevice(token, installId).andExpect(status().isOk());
        assertThat(jdbcTemplate.queryForObject(
            "SELECT user_id FROM devices WHERE install_id = ?", Long.class, installId.toString()))
            .isEqualTo(userId.longValue());
    }

    @Test
    @DisplayName("이미 가입한 이메일은 대소문자가 달라도 409")
    void rejectsDuplicateEmail() throws Exception {
        String email = newEmail();
        signUp(email, PASSWORD).andExpect(status().isCreated());

        signUp(email.toUpperCase(), PASSWORD)
            .andExpect(status().isConflict())
            .andExpect(jsonPath("$.code").value("AUTH_EMAIL_ALREADY_EXISTS"));
    }

    @Test
    @DisplayName("같은 이메일로 동시에 가입해도 하나만 성공함")
    void signsUpOnceConcurrently() throws Exception {
        String email = newEmail();
        Callable<Integer> signUp = () -> signUp(email, PASSWORD).andReturn().getResponse().getStatus();

        try (ExecutorService executor = Executors.newFixedThreadPool(4)) {
            List<Integer> statuses = new ArrayList<>();
            for (Future<Integer> result : executor.invokeAll(Stream.generate(() -> signUp).limit(4).toList())) {
                statuses.add(result.get());
            }
            assertThat(statuses).containsExactlyInAnyOrder(201, 409, 409, 409);
        }
    }

    @Test
    @DisplayName("이메일이나 비밀번호의 형식이 틀리면 400이고, 응답에 비밀번호가 없음")
    void rejectsInvalidSignup() throws Exception {
        for (String email : List.of("", "not-an-email", "a".repeat(250) + "@b.com")) {
            signUp(email, PASSWORD).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("COMMON_INVALID_INPUT"));
        }
        for (String password : List.of("short7!", "a".repeat(65), "has space 1", "한글비밀번호입니다")) {
            String body = signUp(newEmail(), password).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors[0].field").value("password"))
                .andReturn().getResponse().getContentAsString();
            assertThat(body).doesNotContain(password);
        }
        send("signup", "{}").andExpect(status().isBadRequest());
    }

    @Test
    @DisplayName("없는 이메일과 틀린 비밀번호는 같은 401, 빈 값은 400")
    void rejectsWrongCredentials() throws Exception {
        String email = newEmail();
        signUp(email, PASSWORD).andExpect(status().isCreated());

        String wrongPassword = logIn(email, "wrong-password").andExpect(status().isUnauthorized())
            .andExpect(jsonPath("$.code").value("AUTH_INVALID_CREDENTIALS"))
            .andReturn().getResponse().getContentAsString();
        String unknownEmail = logIn(newEmail(), PASSWORD).andExpect(status().isUnauthorized())
            .andReturn().getResponse().getContentAsString();
        assertThat(unknownEmail).isEqualTo(wrongPassword);

        logIn(email, "x".repeat(100)).andExpect(status().isUnauthorized());
        logIn(email, "").andExpect(status().isBadRequest());
    }

    @Test
    @DisplayName("토큰이 없거나, 고쳐졌거나, 만료됐으면 공통 형식의 401")
    void rejectsInvalidToken() throws Exception {
        String email = newEmail();
        signUp(email, PASSWORD).andExpect(status().isCreated());
        String[] parts = token(email).split("\\.");
        String tampered = parts[0] + "." + parts[1] + "." + new StringBuilder(parts[2]).reverse();

        for (String token : List.of(tampered, expiredToken(), "not-a-token")) {
            registerDevice(token, UUID.randomUUID()).andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("COMMON_UNAUTHORIZED"));
        }
        mockMvc.perform(put("/api/devices")).andExpect(status().isUnauthorized());
    }

    @Test
    @DisplayName("쓸 수 없는 토큰이 함께 와도 가입하고 로그인할 수 있음")
    void ignoresTokenOnSignupAndLogin() throws Exception {
        for (String header : List.of("Bearer " + expiredToken(), "Bearer null", "Bearer ")) {
            String body = "{\"email\":\"%s\",\"password\":\"%s\"}".formatted(newEmail(), PASSWORD);
            mockMvc.perform(post("/api/auth/signup").header("Authorization", header)
                .contentType(MediaType.APPLICATION_JSON).content(body)).andExpect(status().isCreated());
            mockMvc.perform(post("/api/auth/login").header("Authorization", header)
                .contentType(MediaType.APPLICATION_JSON).content(body)).andExpect(status().isOk());
        }
    }

    private String expiredToken() {
        Instant now = Instant.now();
        return jwtEncoder.encode(JwtEncoderParameters.from(
            JwsHeader.with(MacAlgorithm.HS256).build(),
            JwtClaimsSet.builder().subject("1")
                .issuedAt(now.minus(8, ChronoUnit.DAYS)).expiresAt(now.minus(1, ChronoUnit.DAYS)).build()))
            .getTokenValue();
    }

    private String newEmail() {
        return "user-" + UUID.randomUUID() + "@hedge.test";
    }

    private String token(String email) throws Exception {
        return JsonPath.read(logIn(email, PASSWORD).andExpect(status().isOk())
            .andReturn().getResponse().getContentAsString(), "$.accessToken");
    }

    private ResultActions signUp(String email, String password) throws Exception {
        return send("signup", "{\"email\":\"%s\",\"password\":\"%s\"}".formatted(email, password));
    }

    private ResultActions logIn(String email, String password) throws Exception {
        return send("login", "{\"email\":\"%s\",\"password\":\"%s\"}".formatted(email, password));
    }

    private ResultActions send(String path, String body) throws Exception {
        return mockMvc.perform(post("/api/auth/" + path).contentType(MediaType.APPLICATION_JSON).content(body));
    }

    private ResultActions registerDevice(String token, UUID installId) throws Exception {
        return mockMvc.perform(put("/api/devices").header("Authorization", "Bearer " + token)
            .contentType(MediaType.APPLICATION_JSON).content("{\"installId\":\"%s\"}".formatted(installId)));
    }
}
