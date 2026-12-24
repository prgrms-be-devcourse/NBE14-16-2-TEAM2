package com.hedge.browser.permission;

import static org.assertj.core.api.Assertions.assertThat;

import com.hedge.browser.permission.SiteAccess.Decision;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.mysql.MySQLContainer;

// local 프로필로 서버를 시작해 연습용 사이트를 확인. 다른 프로필은 SitePermissionTest에서 확인
// 다시 시작하는 상황은 시작할 때 실행되는 메서드를 한 번 더 불러 확인함
@Testcontainers
@SpringBootTest(properties = {
    "hedge.site-policy.blocked-hosts=bank.com",
    "hedge.site-policy.practice-origins=http://192.168.0.10:8090,https://practice.bank.com"
})
@ActiveProfiles("local")
class PracticeSiteTest {

    private static final long LOCAL_USER = PracticeSiteInitializer.LOCAL_USER_ID;
    private static final String PRACTICE = "http://192.168.0.10:8090";

    @Container
    @ServiceConnection
    static final MySQLContainer MYSQL = new MySQLContainer("mysql:8.4");

    @Autowired
    PracticeSiteInitializer initializer;
    @Autowired
    SitePermissionService permissionService;
    @Autowired
    SiteRevocationService revocationService;
    @Autowired
    SitePermissionRepository permissionRepository;
    @Autowired
    TransactionTemplate transaction;
    @Autowired
    JdbcTemplate jdbcTemplate;
    @MockitoBean
    SiteWorkCanceller canceller;

    @Test
    @DisplayName("서버를 시작하면 임시 사용자에게 설정한 주소만 허용됨. 금지 목록에 있는 주소는 넣지 않음")
    void allowsAtStartup() {
        assertThat(jdbcTemplate.queryForList(
            "SELECT CONCAT(user_id, ' ', site_origin, ' ', status) FROM site_permissions", String.class))
            .containsExactly(LOCAL_USER + " " + PRACTICE + " ALLOWED");
        assertThat(permissionService.check(LOCAL_USER, PRACTICE + "/apply"))
            .isEqualTo(new SiteAccess(Decision.ALLOWED, PRACTICE, null));
        assertThat(findAllowedId(LOCAL_USER, PRACTICE)).isPresent();
        assertThat(permissionService.check(LOCAL_USER, "https://practice.bank.com").decision()).isEqualTo(Decision.BLOCKED);
    }

    @Test
    @DisplayName("scheme, host, 포트 중 하나라도 다르면 local 프로필에서도 차단함")
    void blocksOtherAddresses() {
        for (String other : List.of(
            "http://192.168.0.10:8091", "http://192.168.0.10", "https://192.168.0.10:8090", "http://192.168.0.11:8090",
            "http://10.0.2.2:8090", "http://localhost:8090")) {
            assertThat(permissionService.check(LOCAL_USER, other)).isEqualTo(new SiteAccess(Decision.BLOCKED, other, null));
            assertThat(allow(LOCAL_USER, other)).isFalse();
            assertThat(findAllowedId(LOCAL_USER, other)).isEmpty();
        }
    }

    @Test
    @DisplayName("다른 사용자에게는 넣지 않음. 없는 사용자면 넣지 않고 넘어감")
    void keepsOtherUsersOut() {
        long otherUser = insertUser();

        initializer.allowPracticeSites();

        assertThat(permissionService.check(otherUser, PRACTICE).decision()).isEqualTo(Decision.NEEDS_PERMISSION);
        assertThat(findAllowedId(otherUser, PRACTICE)).isEmpty();
        // 워커가 API 서버보다 먼저 시작해 임시 사용자가 아직 없는 상황
        assertThat(permissionRepository.insertIfAbsent(otherUser + 1000, PRACTICE, Instant.now())).isZero();
        assertThat(jdbcTemplate.queryForObject("SELECT COUNT(*) FROM site_permissions", Integer.class)).isEqualTo(1);
    }

    @Test
    @DisplayName("다시 시작해도 한 행이고 처음 허용한 시각을 유지함")
    void keepsRowOnRestart() {
        Map<String, Object> before = row();

        initializer.allowPracticeSites();
        initializer.allowPracticeSites();

        assertThat(row()).isEqualTo(before);
    }

    @Test
    @DisplayName("해제한 사이트는 다시 시작해도 되살리지 않고, 사용자가 다시 허용하면 열 수 있음")
    void keepsRevokedOnRestart() {
        long siteId = findAllowedId(LOCAL_USER, PRACTICE).orElseThrow();
        revocationService.revoke(LOCAL_USER, siteId);
        Map<String, Object> revoked = row();

        initializer.allowPracticeSites();

        assertThat(revoked.get("status")).isEqualTo("REVOKED");
        assertThat(row()).isEqualTo(revoked);
        assertThat(findAllowedId(LOCAL_USER, PRACTICE)).isEmpty();
        assertThat(permissionService.check(LOCAL_USER, PRACTICE).decision()).isEqualTo(Decision.NEEDS_PERMISSION);

        assertThat(allow(LOCAL_USER, PRACTICE)).isTrue();
        assertThat(findAllowedId(LOCAL_USER, PRACTICE)).contains(siteId);
    }

    private Map<String, Object> row() {
        return jdbcTemplate.queryForMap(
            "SELECT id, status, allowed_at, revoked_at, created_at, updated_at FROM site_permissions WHERE user_id = ?",
            LOCAL_USER);
    }

    private long insertUser() {
        String email = UUID.randomUUID() + "@hedge.test";
        jdbcTemplate.update("""
            INSERT INTO users (email, password_hash, created_at, updated_at)
            VALUES (?, '!', UTC_TIMESTAMP(6), UTC_TIMESTAMP(6))
            """, email);
        return jdbcTemplate.queryForObject("SELECT id FROM users WHERE email = ?", Long.class, email);
    }

    private boolean allow(long userId, String siteOrigin) {
        return transaction.execute(status -> permissionService.allow(userId, siteOrigin));
    }

    private Optional<Long> findAllowedId(long userId, String siteOrigin) {
        return transaction.execute(status -> permissionService.findAllowedId(userId, siteOrigin));
    }
}
