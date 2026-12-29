package com.hedge.browser.permission;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.sql.SQLException;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.LockSupport;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.mysql.MySQLContainer;

/**
 * 권한 행의 잠금 순서를 정해진 순서로 겹쳐 확인하는 도구. 실제 Repository를 그대로 부르고, 역할이 있는 스레드만 정한 메서드의
 * 앞이나 뒤에서 멈춤. SQL과 트랜잭션은 바꾸지 않고, 추가로 실행하는 SQL은 CONNECTION_ID()뿐임.
 */
@TestConfiguration
public class SiteLockProbe {

    private static final ThreadLocal<Role> CURRENT = new ThreadLocal<>();

    public static final class Role {

        private final String name;
        private final String pauseAt;
        private final CountDownLatch reached = new CountDownLatch(1);
        private final CountDownLatch released = new CountDownLatch(1);
        private final Map<String, String> firstResults = new ConcurrentHashMap<>();
        private volatile long connection;

        private Role(String name, String pauseAt) {
            this.name = name;
            this.pauseAt = pauseAt;
        }

        public static Role running(String name) {
            return new Role(name, null);
        }

        public static Role pausedAfter(String name, String method) {
            return new Role(name, "after " + method);
        }

        public static Role pausedBefore(String name, String method) {
            return new Role(name, "before " + method);
        }

        public void awaitPaused() throws InterruptedException {
            if (!reached.await(20, TimeUnit.SECONDS)) {
                throw new AssertionError(name + " did not pause " + pauseAt + ": " + firstResults);
            }
        }

        public void release() {
            released.countDown();
        }

        // 이 역할이 부른 Repository 메서드의 첫 결과. 부르지 않았으면 null
        public String firstResult(String method) {
            return firstResults.get(method);
        }

        private void pauseIf(String point) throws InterruptedException {
            if (point.equals(pauseAt) && reached.getCount() > 0) {
                reached.countDown();
                if (!released.await(30, TimeUnit.SECONDS)) {
                    throw new AssertionError(name + " was not released");
                }
            }
        }
    }

    public static <T> Future<T> submit(ExecutorService threads, Role role, Callable<T> body) {
        return threads.submit(() -> {
            CURRENT.set(role);
            try {
                return body.call();
            } finally {
                CURRENT.remove();
            }
        });
    }

    @Bean
    static BeanPostProcessor siteRepositoryHook(ObjectProvider<JdbcTemplate> jdbcTemplate) {
        return new BeanPostProcessor() {
            @Override
            public Object postProcessAfterInitialization(Object bean, String beanName) {
                return bean instanceof SitePermissionRepository ? hook(bean, jdbcTemplate) : bean;
            }
        };
    }

    private static Object hook(Object repository, ObjectProvider<JdbcTemplate> jdbcTemplate) {
        return Proxy.newProxyInstance(SitePermissionRepository.class.getClassLoader(),
            new Class<?>[] {SitePermissionRepository.class}, (proxy, method, args) -> {
                Role role = CURRENT.get();
                if (role != null) {
                    if (role.connection == 0) {
                        role.connection = jdbcTemplate.getObject().queryForObject("SELECT CONNECTION_ID()", Long.class);
                    }
                    role.pauseIf("before " + method.getName());
                }
                Object result;
                try {
                    result = method.invoke(repository, args);
                } catch (InvocationTargetException e) {
                    throw e.getTargetException();
                }
                if (role != null) {
                    role.firstResults.putIfAbsent(method.getName(), String.valueOf(result));
                    role.pauseIf("after " + method.getName());
                }
                return result;
            });
    }

    // 교착(1213)과 잠금 시간 초과(1205)로 InnoDB가 실패시킨 횟수
    public record LockFailures(long deadlocks, long timeouts) {
    }

    // performance_schema는 root만 읽을 수 있음. 테스트의 트랜잭션과 다른 연결을 씀
    public static final class Monitor {

        private final JdbcTemplate root;

        public Monitor(MySQLContainer mysql) {
            root = new JdbcTemplate(new DriverManagerDataSource(mysql.getJdbcUrl(), "root", mysql.getPassword()));
        }

        public LockFailures failures() {
            return new LockFailures(count("lock_deadlocks"), count("lock_timeouts"));
        }

        private long count(String metric) {
            return root.queryForObject(
                "SELECT `COUNT` FROM information_schema.innodb_metrics WHERE name = ? AND status = 'enabled'",
                Long.class, metric);
        }

        // waiter가 holder가 잠근 table을 실제로 기다릴 때까지 확인하고, 기다리는 인덱스의 이름을 돌려줌
        public String awaitWait(Role waiter, Role holder, String table) {
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
            while (System.nanoTime() < deadline) {
                List<String> indexes = root.queryForList("""
                    SELECT l.index_name FROM performance_schema.data_lock_waits w
                    JOIN performance_schema.data_locks l ON l.engine_lock_id = w.requesting_engine_lock_id
                    JOIN performance_schema.threads waiter ON waiter.thread_id = w.requesting_thread_id
                    JOIN performance_schema.threads holder ON holder.thread_id = w.blocking_thread_id
                    WHERE waiter.processlist_id = ? AND holder.processlist_id = ? AND l.object_name = ?
                    """, String.class, waiter.connection, holder.connection, table);
                if (!indexes.isEmpty()) {
                    return indexes.getFirst();
                }
                LockSupport.parkNanos(TimeUnit.MILLISECONDS.toNanos(5));
            }
            throw new AssertionError("%s does not wait for %s on %s. %s %s".formatted(
                waiter.name, holder.name, table, waiter.firstResults, locks(waiter, table)));
        }

        // role이 table에 가진 레코드 잠금. "인덱스 모드 상태" 형식
        public List<String> locks(Role role, String table) {
            return root.queryForList("""
                SELECT CONCAT(l.index_name, ' ', l.lock_mode, ' ', l.lock_status) FROM performance_schema.data_locks l
                JOIN performance_schema.threads t ON t.thread_id = l.thread_id
                WHERE t.processlist_id = ? AND l.object_name = ? AND l.lock_type = 'RECORD'
                """, String.class, role.connection, table);
        }
    }

    // 원인을 따라가 MySQL 오류 번호를 꺼냄. DB의 오류가 아니면 0
    public static int sqlErrorCode(Throwable failure) {
        for (Throwable cause = failure; cause != null; cause = cause.getCause()) {
            if (cause instanceof SQLException e) {
                return e.getErrorCode();
            }
        }
        return 0;
    }
}
