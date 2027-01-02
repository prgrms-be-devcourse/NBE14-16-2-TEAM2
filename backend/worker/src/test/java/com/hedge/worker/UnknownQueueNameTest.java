package com.hedge.worker;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.github.kagkarlsson.scheduler.boot.config.DbSchedulerProperties;
import com.github.kagkarlsson.scheduler.event.AbstractSchedulerListener;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.mysql.MySQLContainer;

/** 새 버전이 등록했거나 기능이 꺼져 처리 코드가 없는 이름. 이 워커가 지우면 등록한 일이 실행되지 않고 사라짐 */
@Testcontainers
@SpringBootTest(properties = "db-scheduler.heartbeat-interval=1s") // 정리는 heartbeat 간격의 두 배마다 실행됨
class UnknownQueueNameTest {

    private static final String NAME = "from-newer-version";

    @Container
    @ServiceConnection
    static final MySQLContainer MYSQL = new MySQLContainer("mysql:8.4");

    @Autowired
    JdbcClient jdbcClient;
    @Autowired
    DbSchedulerProperties properties;
    @Autowired
    Events events;

    @Test
    @DisplayName("application.yml의 정리 유예가 36500일로 읽힘. 단위를 빠뜨리거나 위치가 틀리면 다른 값이 됨")
    void bindsRetention() {
        assertThat(properties.getDeleteUnresolvedAfter()).isEqualTo(Duration.ofDays(36500));
    }

    @Test
    @DisplayName("처리 코드가 없는 이름은 14일 지난 행이 섞여 있어도, 새 행과 다른 워커가 실행 중인 행을 지우거나 바꾸지 않음")
    void keepsRowsWithoutHandler() {
        insert("old", 15, null);
        insert("new", 0, null);
        insert("running", 0, "other-worker");
        List<Map<String, Object>> before = rows();
        await().atMost(Duration.ofSeconds(20)).until(() -> events.unknown.get() > 0);
        int seen = events.cleanups.get();
        await().atMost(Duration.ofSeconds(20)).until(() -> events.cleanups.get() >= seen + 2);

        assertThat(rows()).hasSize(3).isEqualTo(before);
    }

    private void insert(String instance, int daysAgo, String pickedBy) {
        jdbcClient.sql("""
            INSERT INTO scheduled_tasks
                (task_name, task_instance, execution_time, picked, picked_by, last_heartbeat, version)
            VALUES (?, ?, UTC_TIMESTAMP(6) - INTERVAL ? DAY, ?, ?, IF(?, UTC_TIMESTAMP(6), NULL), 1)
            """).params(NAME, instance, daysAgo, pickedBy != null, pickedBy, pickedBy != null).update();
    }

    private List<Map<String, Object>> rows() {
        return jdbcClient.sql("SELECT * FROM scheduled_tasks WHERE task_name = ? ORDER BY task_instance")
            .param(NAME).query().listOfRows();
    }

    static class Events extends AbstractSchedulerListener {

        final AtomicInteger unknown = new AtomicInteger();
        final AtomicInteger cleanups = new AtomicInteger();

        @Override
        public void onSchedulerEvent(SchedulerEventType type) {
            if (type == SchedulerEventType.UNRESOLVED_TASK) {
                unknown.incrementAndGet();
            } else if (type == SchedulerEventType.RAN_DETECT_DEAD) {
                cleanups.incrementAndGet();
            }
        }
    }

    @TestConfiguration
    static class Beans {

        @Bean
        Events events() {
            return new Events();
        }
    }
}
