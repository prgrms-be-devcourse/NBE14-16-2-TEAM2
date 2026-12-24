package com.hedge.agent.tool;

// 도구가 돌려주는 내용
public sealed interface ToolData permits SearchResults, Page, UserReply {
}
