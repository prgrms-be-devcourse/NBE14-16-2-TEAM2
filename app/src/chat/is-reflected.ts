import type { Conversation } from '@/api/messages';

// 보냈지만 응답을 받지 못한 것. 최신 대화에서 반영됐는지 확인하는 데 사용
export type Sent =
  | { type: 'REQUEST'; text: string; afterId: number } // afterId: 보낼 때 마지막 메시지의 id
  | { type: 'DECISION'; taskId: number; planVersion: number }
  | { type: 'ANSWER'; taskId: number; messageId: number; text: string | null }; // 선택지를 눌렀으면 null

// 새 요청의 기록. 대화를 받기 전에는 예전에 보낸 같은 글과 구분할 수 없으므로 null이고, 보내면 안 됨
export function toRequest(text: string, conversation: Conversation | null): Sent | null {
  return conversation && { type: 'REQUEST', text, afterId: conversation.messages.at(-1)?.id ?? 0 };
}

// 대화에 반영됐는지. 승인과 선택지는 그 카드를 더 기다리지 않으면 반영된 것으로 봄
// 글로 쓴 답은 작업이 만료되거나 취소돼도 카드를 더 기다리지 않으므로, 내 메시지로 남았을 때만 반영된 것으로 봄
export function isReflected(sent: Sent, { messages, activeTasks }: Conversation): boolean {
  switch (sent.type) {
    case 'REQUEST':
      return messages.some(
        (message) =>
          message.id > sent.afterId && message.role === 'USER' && message.content === sent.text,
      );
    case 'DECISION':
      return !activeTasks.some(
        (task) =>
          task.taskId === sent.taskId &&
          task.planVersion === sent.planVersion &&
          task.status === 'AWAITING_APPROVAL',
      );
    case 'ANSWER':
      if (sent.text !== null) {
        return messages.some(
          (message) =>
            message.id > sent.messageId &&
            message.taskId === sent.taskId &&
            message.role === 'USER' &&
            message.content === sent.text,
        );
      }
      return !activeTasks.some(
        (task) => task.pendingMessageId === sent.messageId && task.status === 'AWAITING_INPUT',
      );
  }
}
