package com.hedge.agent.loop;

import com.hedge.agent.tool.ToolCall;
import com.hedge.agent.tool.ToolResult;

// 끝난 도구 호출 하나. INPUT 하나를 명령 여러 줄로 저장했으면 한 줄을 한 단계로 되살려도 됨
public record ToolStep(ToolCall call, ToolResult result) {
}
