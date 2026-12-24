package com.hedge.browser.permission;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.BDDMockito.given;
import static org.mockito.BDDMockito.willAnswer;
import static org.mockito.BDDMockito.willThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

import com.hedge.browser.permission.SiteAccess.Decision;
import com.hedge.common.error.BusinessException;
import com.hedge.common.error.CommonErrorCode;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.stream.IntStream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;
import org.springframework.beans.factory.NoSuchBeanDefinitionException;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.ApplicationContext;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.IllegalTransactionStateException;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.mysql.MySQLContainer;

// 실제 MySQL의 잠금과 제약을 확인. 작업, 명령, 제안의 취소는 17~19번이 준비되기 전이라 mock
@Testcontainers
@SpringBootTest(properties = {
    "hedge.site-policy.blocked-hosts=bank.com",
    "hedge.site-policy.practice-origins=http://192.168.0.10:8090"
})
class SitePermissionTest {

    private static final String SITE = "https://example.com";
    private static final String PRACTICE = "http://192.168.0.10:8090";

    @Container
    @ServiceConnection
    static final MySQLContainer MYSQL = new MySQLContainer("mysql:8.4");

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
    @Autowired
    ApplicationContext context;
    @MockitoBean
    SiteWorkCanceller canceller;

    long userId;

    @BeforeEach
    void createUser() {
        userId = insertUser();
    }

    @Test
    @DisplayName("허용하지 않은 사이트는 카드를 만들고 명령에는 쓸 수 없음. 조회만으로 저장하지 않음")
    void requiresPermission() {
        SiteAccess access = permissionService.check(userId, SITE + "/meetup/apply");

        assertThat(access.decision()).isEqualTo(Decision.NEEDS_PERMISSION);
        assertThat(access.card().siteOrigin()).isEqualTo(SITE);
        assertThat(findAllowedId(userId, SITE)).isEmpty();
        assertThat(countRows()).isZero();
    }

    @Test
    @DisplayName("허용하면 그 사용자의 그 origin만 쓸 수 있음")
    void allowsExactOriginForOneUser() {
        allow(userId, SITE);
        long otherUser = insertUser();

        assertThat(permissionService.check(userId, SITE + "/a")).isEqualTo(new SiteAccess(Decision.ALLOWED, SITE, null));
        assertThat(findAllowedId(userId, SITE)).contains(siteId());
        assertThat(permissionService.check(otherUser, SITE).decision()).isEqualTo(Decision.NEEDS_PERMISSION);
        assertThat(findAllowedId(otherUser, SITE)).isEmpty();
        for (String other : List.of("https://example.com:8443", "https://www.example.com")) {
            assertThat(permissionService.check(userId, other).decision()).isEqualTo(Decision.NEEDS_PERMISSION);
            assertThat(findAllowedId(userId, other)).isEmpty();
        }
        // 정규화하지 않은 값은 같은 사이트라도 거절
        assertThat(findAllowedId(userId, SITE + "/")).isEmpty();
        assertThat(findAllowedId(userId, "https://EXAMPLE.com")).isEmpty();
    }

    @Test
    @DisplayName("금지 목록은 사용자의 허용보다 우선함")
    void blockedSiteWins() {
        // 허용한 뒤에 금지 목록에 추가된 상황
        allowIgnoringPolicy("https://bank.com");

        assertThat(permissionService.check(userId, "https://bank.com/login"))
            .isEqualTo(new SiteAccess(Decision.BLOCKED, "https://bank.com", null));
        assertThat(findAllowedId(userId, "https://bank.com")).isEmpty();
        assertThat(allow(userId, "https://a.bank.com")).isFalse();
        assertThat(allow(userId, "http://192.168.0.10:8090")).isFalse();
        assertThat(allow(userId, "https://user@example.com")).isFalse();
        assertThat(permissionService.check(userId, "https://user@example.com"))
            .isEqualTo(new SiteAccess(Decision.BLOCKED, null, null));
        assertThat(countRows()).isEqualTo(1);
    }

    @Test
    @DisplayName("local 프로필이 아니면 연습용 사이트를 설정해도 넣지 않고 차단함")
    void ignoresPracticeSitesOutsideLocal() {
        assertThat(context.getBeanNamesForType(PracticeSiteInitializer.class)).isEmpty();
        assertThat(jdbcTemplate.queryForObject(
            "SELECT COUNT(*) FROM site_permissions WHERE site_origin = ?", Integer.class, PRACTICE)).isZero();
        assertThat(permissionService.check(userId, PRACTICE + "/apply"))
            .isEqualTo(new SiteAccess(Decision.BLOCKED, PRACTICE, null));
        assertThat(allow(userId, PRACTICE)).isFalse();
        assertThat(findAllowedId(userId, PRACTICE)).isEmpty();
    }

    @Test
    @DisplayName("전달끼리는 서로 기다리지 않음")
    void deliveriesShareLock() throws Exception {
        allow(userId, SITE);
        long siteId = siteId();
        try (ExecutorService executor = Executors.newSingleThreadExecutor()) {
            Optional<Long> other = transaction.execute(status -> {
                assertThat(permissionService.findAllowedId(userId, SITE)).contains(siteId);
                try {
                    return executor.submit(() -> findAllowedId(userId, SITE)).get(10, TimeUnit.SECONDS);
                } catch (Exception e) {
                    throw new IllegalStateException(e);
                }
            });
            assertThat(other).contains(siteId);
        }
    }

    @Test
    @DisplayName("먼저 시작한 트랜잭션도 그 뒤에 커밋된 해제를 봄. 잠그지 않는 check는 보지 못함")
    void seesRevokeCommittedAfterSnapshot() throws Exception {
        allow(userId, SITE);
        long siteId = siteId();
        try (ExecutorService executor = Executors.newSingleThreadExecutor()) {
            transaction.executeWithoutResult(status -> {
                assertThat(permissionService.check(userId, SITE).decision()).isEqualTo(Decision.ALLOWED);
                try {
                    executor.submit(() -> revocationService.revoke(userId, siteId)).get(10, TimeUnit.SECONDS);
                } catch (Exception e) {
                    throw new IllegalStateException(e);
                }
                // REPEATABLE READ의 일반 조회는 트랜잭션을 시작할 때의 내용을 봄
                assertThat(permissionService.check(userId, SITE).decision()).isEqualTo(Decision.ALLOWED);
                assertThat(permissionService.findAllowedId(userId, SITE)).isEmpty();
            });
        }
    }

    @Test
    @DisplayName("동시에 처음 허용해도 한 행만 저장하고 실패하지 않음")
    void allowsConcurrently() throws Exception {
        CountDownLatch start = new CountDownLatch(1);
        try (ExecutorService executor = Executors.newFixedThreadPool(8)) {
            List<Future<Boolean>> results = IntStream.range(0, 8).mapToObj(i -> executor.submit(() -> {
                start.await();
                return allow(userId, SITE);
            })).toList();
            start.countDown();
            for (Future<Boolean> result : results) {
                assertThat(result.get(20, TimeUnit.SECONDS)).isTrue();
            }
        }
        assertThat(countRows()).isEqualTo(1);
    }

    @Test
    @DisplayName("다시 허용해도 처음 시각을 유지하고, 해제한 뒤 허용하면 같은 행의 시각을 바꿈")
    void reusesRow() {
        allow(userId, SITE);
        SitePermission first = onlyPermission();
        assertThat(first.getAllowedAt()).isBetween(Instant.now().minus(Duration.ofMinutes(1)), Instant.now().plusSeconds(1));
        assertThat(first.getCreatedAt()).isEqualTo(first.getAllowedAt());
        // 컴퓨터 시간대와 상관없이 UTC로 저장
        assertThat(jdbcTemplate.queryForObject(
            "SELECT ABS(TIMESTAMPDIFF(SECOND, allowed_at, UTC_TIMESTAMP(6))) FROM site_permissions WHERE id = ?",
            Long.class, first.getId())).isLessThan(60);

        allow(userId, SITE);
        assertThat(onlyPermission().getAllowedAt()).isEqualTo(first.getAllowedAt());

        revocationService.revoke(userId, first.getId());
        assertThat(jdbcTemplate.queryForObject(
            "SELECT status = 'REVOKED' AND revoked_at IS NOT NULL AND revoked_at = updated_at FROM site_permissions WHERE id = ?",
            Boolean.class, first.getId())).isTrue();

        allow(userId, SITE);
        SitePermission again = onlyPermission();
        assertThat(again.getId()).isEqualTo(first.getId());
        assertThat(again.getAllowedAt()).isAfter(first.getAllowedAt());
        assertThat(again.getRevokedAt()).isNull();
        assertThat(again.getCreatedAt()).isEqualTo(first.getCreatedAt());
    }

    @Test
    @DisplayName("해제하면 작업을 먼저 잠근 뒤 취소하고 더는 쓸 수 없음. 다시 해제해도 성공")
    void revokes() {
        allow(userId, SITE);
        long siteId = siteId();
        willAnswer(call -> {
            assertThat(status(siteId)).isEqualTo("ALLOWED"); // 아직 권한 행을 바꾸기 전
            return null;
        }).given(canceller).lockTasks(userId, siteId, SITE);
        willAnswer(call -> {
            assertThat(status(siteId)).isEqualTo("REVOKED"); // 같은 트랜잭션이라 바뀐 상태가 보임
            return null;
        }).given(canceller).cancelPending(userId, siteId, SITE);

        revocationService.revoke(userId, siteId);
        revocationService.revoke(userId, siteId);

        InOrder order = inOrder(canceller);
        order.verify(canceller).lockTasks(userId, siteId, SITE);
        order.verify(canceller).isExecuting(userId, siteId, SITE);
        order.verify(canceller).cancelPending(userId, siteId, SITE);
        order.verifyNoMoreInteractions();
        assertThat(findAllowedId(userId, SITE)).isEmpty();
        assertThat(permissionService.check(userId, SITE).decision()).isEqualTo(Decision.NEEDS_PERMISSION);
        assertThat(permissionService.findAllowed(userId)).isEmpty();
    }

    @Test
    @DisplayName("없는 기록과 다른 사용자의 기록은 똑같이 404")
    void hidesOtherUsersPermission() {
        allow(userId, SITE);
        long siteId = siteId();

        for (long[] target : new long[][] {{insertUser(), siteId}, {userId, siteId + 1000}}) {
            assertThatThrownBy(() -> revocationService.revoke(target[0], target[1]))
                .isInstanceOfSatisfying(BusinessException.class,
                    e -> assertThat(e.getErrorCode()).isEqualTo(CommonErrorCode.NOT_FOUND));
        }
        verifyNoInteractions(canceller);
        assertThat(status(siteId)).isEqualTo("ALLOWED");
    }

    @Test
    @DisplayName("실행 중인 작업이 있으면 409이고 해제하지 않음")
    void rejectsWhileExecuting() {
        allow(userId, SITE);
        long siteId = siteId();
        given(canceller.isExecuting(userId, siteId, SITE)).willReturn(true);

        assertThatThrownBy(() -> revocationService.revoke(userId, siteId))
            .isInstanceOfSatisfying(BusinessException.class,
                e -> assertThat(e.getErrorCode()).isEqualTo(SitePermissionErrorCode.EXECUTION_IN_PROGRESS));
        verify(canceller, never()).cancelPending(anyLong(), anyLong(), anyString());
        assertThat(status(siteId)).isEqualTo("ALLOWED");
    }

    @Test
    @DisplayName("취소에 실패하거나 취소할 구현이 없으면 해제도 되돌림")
    void rollsBackWithoutCancellation() {
        allow(userId, SITE);
        long siteId = siteId();
        willThrow(new IllegalStateException("cancel failed")).given(canceller).cancelPending(userId, siteId, SITE);
        assertThatThrownBy(() -> revocationService.revoke(userId, siteId)).isInstanceOf(IllegalStateException.class);
        assertThat(status(siteId)).isEqualTo("ALLOWED");

        @SuppressWarnings("unchecked")
        ObjectProvider<SiteWorkCanceller> missing = mock(ObjectProvider.class);
        given(missing.getObject()).willThrow(new NoSuchBeanDefinitionException(SiteWorkCanceller.class));
        SiteRevocationService unconnected = new SiteRevocationService(permissionRepository, missing);
        assertThatThrownBy(() -> transaction.executeWithoutResult(status -> unconnected.revoke(userId, siteId)))
            .isInstanceOf(NoSuchBeanDefinitionException.class);
        assertThat(status(siteId)).isEqualTo("ALLOWED");
    }

    @Test
    @DisplayName("전달이 먼저 확인하면 해제가 커밋을 기다리고, 그다음 전달은 막힘")
    void revokeWaitsForDelivery() throws Exception {
        allow(userId, SITE);
        long siteId = siteId();
        try (ExecutorService executor = Executors.newSingleThreadExecutor()) {
            Future<?> revoke = transaction.execute(status -> {
                assertThat(permissionService.findAllowedId(userId, SITE)).contains(siteId);
                Future<?> started = executor.submit(() -> revocationService.revoke(userId, siteId));
                assertThatThrownBy(() -> started.get(1, TimeUnit.SECONDS)).isInstanceOf(TimeoutException.class);
                return started;
            });
            revoke.get(20, TimeUnit.SECONDS);
        }
        assertThat(findAllowedId(userId, SITE)).isEmpty();
    }

    @Test
    @DisplayName("해제가 먼저 시작되면 전달의 확인이 커밋을 기다렸다가 막힘")
    void deliveryWaitsForRevoke() throws Exception {
        allow(userId, SITE);
        long siteId = siteId();
        try (ExecutorService executor = Executors.newSingleThreadExecutor()) {
            Future<Optional<Long>> delivery = transaction.execute(status -> {
                revocationService.revoke(userId, siteId);
                Future<Optional<Long>> started = executor.submit(() -> findAllowedId(userId, SITE));
                assertThatThrownBy(() -> started.get(1, TimeUnit.SECONDS)).isInstanceOf(TimeoutException.class);
                return started;
            });
            assertThat(delivery.get(20, TimeUnit.SECONDS)).isEmpty();
        }
    }

    @Test
    @DisplayName("명령을 만들 때의 확인도 결과는 check와 같음")
    void checksForShare() {
        allow(userId, SITE);
        allowIgnoringPolicy("https://bank.com");

        for (String url : List.of(SITE + "/a", "https://www.example.com/a", "https://bank.com/login")) {
            assertThat(checkForShare(url)).isEqualTo(permissionService.check(userId, url));
        }
        assertThat(checkForShare(SITE + "/a").decision()).isEqualTo(Decision.ALLOWED);
    }

    @Test
    @DisplayName("명령을 만들 때 확인하면 해제가 커밋을 기다리고, 먼저 해제됐으면 다시 허용을 물음")
    void revokeWaitsForCheckForShare() throws Exception {
        allow(userId, SITE);
        long siteId = siteId();
        try (ExecutorService executor = Executors.newSingleThreadExecutor()) {
            Future<?> revoke = transaction.execute(status -> {
                assertThat(permissionService.checkForShare(userId, SITE).decision()).isEqualTo(Decision.ALLOWED);
                Future<?> started = executor.submit(() -> revocationService.revoke(userId, siteId));
                assertThatThrownBy(() -> started.get(1, TimeUnit.SECONDS)).isInstanceOf(TimeoutException.class);
                return started;
            });
            revoke.get(20, TimeUnit.SECONDS);
        }
        assertThat(checkForShare(SITE).decision()).isEqualTo(Decision.NEEDS_PERMISSION);
    }

    @Test
    @DisplayName("트랜잭션 밖에서는 잠금이 바로 풀리므로 호출할 수 없음")
    void requiresTransaction() {
        assertThatThrownBy(() -> permissionService.findAllowedId(userId, SITE))
            .isInstanceOf(IllegalTransactionStateException.class);
        assertThatThrownBy(() -> permissionService.allow(userId, SITE))
            .isInstanceOf(IllegalTransactionStateException.class);
        assertThatThrownBy(() -> permissionService.checkForShare(userId, SITE))
            .isInstanceOf(IllegalTransactionStateException.class);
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

    private void allowIgnoringPolicy(String siteOrigin) {
        transaction.executeWithoutResult(status -> permissionRepository.allow(userId, siteOrigin, Instant.now()));
    }

    private Optional<Long> findAllowedId(long userId, String siteOrigin) {
        return transaction.execute(status -> permissionService.findAllowedId(userId, siteOrigin));
    }

    private SiteAccess checkForShare(String url) {
        return transaction.execute(status -> permissionService.checkForShare(userId, url));
    }

    private SitePermission onlyPermission() {
        assertThat(countRows()).isEqualTo(1);
        return permissionService.findAllowed(userId).getFirst();
    }

    private long siteId() {
        return onlyPermission().getId();
    }

    private String status(long siteId) {
        return jdbcTemplate.queryForObject("SELECT status FROM site_permissions WHERE id = ?", String.class, siteId);
    }

    private int countRows() {
        return jdbcTemplate.queryForObject(
            "SELECT COUNT(*) FROM site_permissions WHERE user_id = ?", Integer.class, userId);
    }
}
