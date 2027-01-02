import type { ActiveTask } from '@/api/messages';
import type { Message } from '@/chat/messages';

// 지금 답할 수 있는 카드인지. 질문, 사이트 허용, 직접 하기 카드에 사용 (공통 계약 03)
// 승인 카드는 pendingMessageId가 null이라 여기서는 항상 false. 승인 카드는 canDecide로 확인
export function canAnswer(message: Message, activeTasks: ActiveTask[]): boolean {
  return activeTasks.some(
    (task) => task.pendingMessageId === message.id && task.status === 'AWAITING_INPUT',
  );
}

// 답을 기다리는 카드 중 가장 최근 것. 없으면 null
export function findWaitingCard<T extends Message['type']>(
  type: T,
  messages: Message[],
  activeTasks: ActiveTask[],
): Extract<Message, { type: T }> | null {
  const card = messages.findLast(
    (message) => message.type === type && canAnswer(message, activeTasks),
  );
  return (card as Extract<Message, { type: T }> | undefined) ?? null;
}
