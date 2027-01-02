import type { Conversation } from '@/api/messages';

// 보냈지만 응답을 받지 못한 것. 최신 대화에서 반영됐는지 확인하는 데 사용
export type Sent =
  | { type: 'REQUEST'; text: string; afterId: number; afterTaskId: number } // 보낼 때 마지막 메시지와 작업의 번호
  | { type: 'DECISION'; taskId: number; planVersion: number }
  | { type: 'CANCEL'; taskId: number }
  | { type: 'ANSWER'; taskId: number; messageId: number; text: string | null }; // 선택지를 눌렀으면 null

// 새 요청의 기록. 대화를 받기 전에는 예전에 보낸 같은 글과 구분할 수 없으므로 null이고, 보내면 안 됨
export function toRequest(text: string, conversation: Conversation | null): Sent | null {
  if (conversation === null) {
    return null;
  }
  const { messages, activeTasks } = conversation;
  const taskIds = [...messages, ...activeTasks].map(({ taskId }) => taskId);
  return {
    type: 'REQUEST',
    text,
    afterId: messages.at(-1)?.id ?? 0,
    afterTaskId: Math.max(0, ...taskIds),
  };
}

// 대화에 반영됐는지. 승인과 선택지는 그 카드를 더 기다리지 않으면 반영된 것으로 봄
// 글로 쓴 답은 작업이 만료되거나 취소돼도 카드를 더 기다리지 않으므로, 내 메시지로 남았을 때만 반영된 것으로 봄
// 글이 같아도 다른 요청이나 다른 카드의 답일 수 있음. 확실하지 않으면 false로 두어 키와 안내를 남김
export function isReflected(sent: Sent, conversation: Conversation): boolean {
  const { messages, activeTasks } = conversation;
  switch (sent.type) {
    case 'REQUEST':
      // 서버는 요청을 새 작업의 첫 메시지로 남김. 두 번째부터는 카드의 답이나 거절한 이유
      return (
        hasAllAfter(conversation, sent.afterId) &&
        messages.some(
          (message, index) =>
            message.taskId > sent.afterTaskId &&
            message.role === 'USER' &&
            message.content === sent.text &&
            messages.findIndex(({ taskId }) => taskId === message.taskId) === index,
        )
      );
    case 'DECISION':
      return !activeTasks.some(
        (task) =>
          task.taskId === sent.taskId &&
          task.planVersion === sent.planVersion &&
          task.status === 'AWAITING_APPROVAL',
      );
    case 'CANCEL':
      // 반영됐는지 확인하는 동안에는 취소한 작업도 목록에 남음
      return !activeTasks.some(
        (task) => task.taskId === sent.taskId && task.status !== 'CANCELED',
      );
    case 'ANSWER':
      if (sent.text !== null) {
        // 카드 다음에 오는 첫 내 메시지가 그 카드의 답. 그 뒤의 같은 글은 다른 카드의 답
        const reply = messages.find(
          (message) =>
            message.id > sent.messageId && message.taskId === sent.taskId && message.role === 'USER',
        );
        return hasAllAfter(conversation, sent.messageId) && reply?.content === sent.text;
      }
      return !activeTasks.some(
        (task) => task.pendingMessageId === sent.messageId && task.status === 'AWAITING_INPUT',
      );
  }
}

// 최근 메시지만 받으므로, 이 메시지 다음부터 빠짐없이 받았는지. 빠졌으면 무엇이 먼저 온 메시지인지 알 수 없음
function hasAllAfter({ hasMore, messages }: Conversation, messageId: number): boolean {
  return !hasMore || messages.some(({ id }) => id <= messageId);
}
