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

// 카드에 답한 내용. 선택지나 직접 쓴 글 중 하나만 보냄. 글은 질문 카드에만 쓸 수 있음
export type Answer = { optionId: string } | { text: string };

// 기다리는 카드(messageId)에 답함. 서버는 접수만 하고, 이어지는 결과는 대화 조회로 받음
export async function answerCard(
  deviceId: number,
  requestKey: string,
  taskId: number,
  messageId: number,
  answer: Answer,
): Promise<void> {
  await apiRequest(`/api/tasks/${taskId}/messages`, {
    method: 'POST',
    headers: writeHeaders(deviceId, requestKey),
    body: { messageId, ...answer },
  });
}

// 취소하거나 이어서 한 뒤의 작업
type ChangedTask = {
  taskId: number;
  status: TaskStatus;
  reconciliationRequired: boolean; // 이미 보낸 쓰기가 사이트에 반영됐는지 확인하는 중인지
};

// 끝나지 않은 작업을 멈추고 취소. 어느 폰에서나 할 수 있어 Device-Id가 필요 없음
export async function cancelTask(requestKey: string, taskId: number): Promise<ChangedTask> {
  return apiRequest<ChangedTask>(`/api/tasks/${taskId}/cancel`, {
    method: 'POST',
    headers: { 'Idempotency-Key': requestKey },
  });
}

// 앱이 응답하지 않아 멈춘 작업(AWAITING_APP)을 이 폰에서 이어서 함
export async function resumeTask(deviceId: number, taskId: number): Promise<ChangedTask> {
  return apiRequest<ChangedTask>(`/api/tasks/${taskId}/resume`, {
    method: 'POST',
    headers: { 'Device-Id': String(deviceId) },
  });
}

function writeHeaders(deviceId: number, requestKey: string): Record<string, string> {
  return { 'Device-Id': String(deviceId), 'Idempotency-Key': requestKey };
}
