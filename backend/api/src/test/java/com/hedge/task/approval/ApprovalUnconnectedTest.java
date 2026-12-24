package com.hedge.task.approval;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.hedge.agent.tool.ActCall;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.NoSuchBeanDefinitionException;
import org.springframework.beans.factory.annotation.Autowired;

// 운영 코드 그대로. 작업, 화면, 사이트 권한 구현이 아직 없음
class ApprovalUnconnectedTest extends ApprovalTestSupport {

    @Autowired
    WriteGate writeGate;

    @Test
    @DisplayName("확인할 구현이 없으면 제안, 승인, 쓰기가 모두 실패하고 아무것도 바뀌지 않음")
    void changesNothing() throws Exception {
        assertThatThrownBy(() -> propose(TASK, PLAN)).isInstanceOf(NoSuchBeanDefinitionException.class);
        assertThatThrownBy(() -> transaction.execute(tx -> writeGate.authorize(TASK, ActCall.click(3))))
            .isInstanceOf(NoSuchBeanDefinitionException.class);
        approve(1).andExpect(status().isInternalServerError())
            .andExpect(jsonPath("$.code").value("COMMON_INTERNAL_ERROR"));

        assertThat(taskStatus(TASK)).isEqualTo("PLANNING");
        assertThat(planStatuses(TASK)).isEmpty();
        assertNotApproved();
    }
}
