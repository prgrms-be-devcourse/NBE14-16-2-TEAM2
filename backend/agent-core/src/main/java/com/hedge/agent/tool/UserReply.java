package com.hedge.agent.tool;

// ask에 대한 사용자의 답. content는 QUESTION에 답한 글이고 나머지는 null. RESULT에는 답이 없음
public record UserReply(Type type, String content) implements ToolData {

    // 차례로 QUESTION에 답함, PLAN을 승인함, PLAN을 거절함, HANDOFF에서 [계속]을 누름
    public enum Type { ANSWERED, APPROVED, REJECTED, CONTINUED }
}
