import { apiRequest } from '@/api/client';
import type { TaskStatus } from '@/api/messages';
import type { Decision } from '@/chat/messages';

type CreatedTask = { taskId: number; status: TaskStatus };

// 새 요청을 보냄. 서버는 접수만 하고 바로 답하며, 결과는 대화 조회로 받음
// requestKey: 같은 요청을 다시 보낼 때 같은 값을 써야 서버가 중복을 알 수 있음
export async function createTask(
  deviceId: number,
  requestKey: string,
  request: string,
): Promise<CreatedTask> {
  return apiRequest<CreatedTask>('/api/tasks', {
    method: 'POST',
    headers: writeHeaders(deviceId, requestKey),
    body: { request },
  });
}

// 화면에 보인 제안(planVersion)을 승인하거나 거절
export async function decideTask(
  deviceId: number,
  requestKey: string,
  taskId: number,
  decision: Decision,
  planVersion: number,
): Promise<void> {
  await apiRequest(`/api/tasks/${taskId}/approval`, {
    method: 'POST',
    headers: writeHeaders(deviceId, requestKey),
    body: { decision, planVersion },
  });
}

function writeHeaders(deviceId: number, requestKey: string): Record<string, string> {
  return { 'Device-Id': String(deviceId), 'Idempotency-Key': requestKey };
}
