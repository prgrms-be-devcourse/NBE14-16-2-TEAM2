import { apiRequest } from '@/api/client';

export type TaskStatus =
  | 'RECEIVED'
  | 'PLANNING'
  | 'AWAITING_INPUT'
  | 'AWAITING_APPROVAL'
  | 'APPROVED'
  | 'EXECUTING'
  | 'AWAITING_APP'
  | 'COMPLETED'
  | 'REJECTED'
  | 'CANCELED'
  | 'EXPIRED'
  | 'FAILED';

// 끝나지 않은 작업과, 취소했지만 반영됐는지 확인하는 작업
export type ActiveTask = {
  taskId: number;
  status: TaskStatus;
  planVersion: number | null; // 지금 제안의 버전. 아직 승인하지 않은 제안일 수도 있음
  pendingMessageId: number | null;
  expiresAt: string | null;
  reconciliationRequired: boolean; // 쓰기가 반영됐는지 확인해야 하는지
};

// 작업만 따로 조회하는 API가 없어 대화 조회를 사용
export async function getActiveTasks(): Promise<ActiveTask[]> {
  const { activeTasks } = await apiRequest<{ activeTasks: ActiveTask[] }>('/api/messages?limit=1');
  return activeTasks;
}
