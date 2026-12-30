import type { ActiveTask } from '@/api/messages';
import type { Message } from '@/chat/messages';

// 승인과 거절을 누를 수 있는 카드인지. 지난 카드는 대화에 남아 있어도 누를 수 없음 (공통 계약 03)
export function canDecide(message: Message, activeTasks: ActiveTask[]): boolean {
  if (message.type !== 'PLAN') {
    return false;
  }

  // some: 진행 중인 작업(task)을 하나씩 넣어 보고, 하나라도 true면 true
  return activeTasks.some(
    (task) =>
      task.taskId === message.taskId && // 이 카드의 작업이고
      task.planVersion === message.payload.planVersion && // 지금 제안이고
      task.status === 'AWAITING_APPROVAL', // 승인을 기다리는 중
  );
}
