package com.hedge.agent.loop;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

import com.hedge.agent.loop.LoopResult.RunOnPhone;
import com.hedge.agent.tool.ActCall;
import com.hedge.agent.tool.AskCall;
import com.hedge.agent.tool.ReadCall;
import com.hedge.agent.tool.SearchCall;
import com.hedge.agent.tool.ToolCall;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class LoopResultTest {

    @Test
    @DisplayName("폰에서 실행하는 도구만 폰으로 보낼 수 있음")
    void acceptsOnlyPhoneTools() {
        assertThat(new RunOnPhone(ActCall.click(3)).call()).isEqualTo(ActCall.click(3));
        assertThat(new RunOnPhone(new ReadCall(null)).call()).isEqualTo(new ReadCall(null));

        List<ToolCall> others = List.of(
                new ReadCall("https://example.com"), new SearchCall("모임"), AskCall.question("언제로 할까요?", List.of()));
        for (ToolCall call : others) {
            assertThatIllegalArgumentException().isThrownBy(() -> new RunOnPhone(call));
        }
    }
}
