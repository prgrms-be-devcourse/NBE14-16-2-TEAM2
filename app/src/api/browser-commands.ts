import { apiRequest } from '@/api/client';
import type { ExecutionResult } from '@/browser/check-command';
import type { Command } from '@/browser/page-script';

// 이 폰이 실행할 명령 하나를 가져옴. 없으면 null (서버는 204로 답함)
// 결과를 보내지 않은 명령이 있으면 만료될 때까지 같은 명령을 다시 받음
export async function claimCommand(deviceId: number): Promise<Command | null> {
  const command = await apiRequest<Command | undefined>('/api/browser-commands/claim', {
    method: 'POST',
    headers: { 'Device-Id': String(deviceId) },
  });
  return command ?? null;
}

export function sendCommandResult(deviceId: number, commandId: number, result: ExecutionResult) {
  return apiRequest<void>(`/api/browser-commands/${commandId}/result`, {
    method: 'POST',
    headers: { 'Device-Id': String(deviceId) },
    body: result,
  });
}
