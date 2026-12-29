import type { Conversation } from '@/api/messages';

// 보냈지만 응답을 받지 못한 것. 최신 대화에서 반영됐는지 확인하는 데 사용
export type Sent =
  | { type: 'REQUEST'; text: string; afterId: number } // afterId: 보낼 때 마지막 메시지의 id
  | { type: 'DECISION'; taskId: number; planVersion: number }
  | { type: 'ANSWER'; messageId: number; text: string | null }; // 선택지를 눌렀으면 null

// 대화에 반영됐는지. 승인과 답은 그 카드를 더 기다리지 않으면 반영된 것으로 봄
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
      return !activeTasks.some(
        (task) => task.pendingMessageId === sent.messageId && task.status === 'AWAITING_INPUT',
      );
  }
}
