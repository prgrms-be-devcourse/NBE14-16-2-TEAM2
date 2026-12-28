import type { ActiveTask } from '@/api/messages';
import type { CommandPermission } from '@/browser/check-command';

// 앱이 명령을 받으러 가야 하는 작업인지. 사용자의 답이나 승인을 기다리는 작업에는 명령이 없음 (공통 계약 02)
export function mayHaveCommand({ status, reconciliationRequired }: ActiveTask): boolean {
  return (
    status === 'PLANNING' ||
    status === 'APPROVED' ||
    status === 'EXECUTING' ||
    reconciliationRequired
  );
}

// 지금 하는 일을 구분하는 값. 명령이 있을 작업이 없으면 null
// 같은 작업이어도 제안을 만들 때(read)와 승인한 뒤 실행할 때(write)는 다른 일로 봄
export function toWorkKey(activeTasks: ActiveTask[]): string | null {
  const task = activeTasks.find(mayHaveCommand);
  if (!task) {
    return null;
  }
  return `${task.taskId}:${task.planVersion}:${task.status === 'PLANNING' ? 'read' : 'write'}`;
}

// 서버의 작업 상태로 승인 정보를 만듦
// planVersion은 승인을 기다리는 제안의 버전일 수도 있으므로, 승인한 뒤의 상태일 때만 승인한 버전으로 봄
export function toPermission(
  taskId: number,
  activeTasks: ActiveTask[],
  allowedOrigins: string[],
): CommandPermission {
  const task = activeTasks.find((activeTask) => activeTask.taskId === taskId);
  const isApproved =
    task !== undefined &&
    (task.status === 'APPROVED' || task.status === 'EXECUTING') &&
    !task.reconciliationRequired;
  return isApproved
    ? { taskId, approvedPlanVersion: task.planVersion, allowedOrigins }
    : { taskId: null, approvedPlanVersion: null, allowedOrigins };
}
