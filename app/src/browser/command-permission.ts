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
