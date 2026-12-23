import { apiRequest } from '@/api/client';

// 서버와 DB가 정상이면 UP. DB에 문제가 있으면 서버가 503으로 답하므로 ApiError 발생
export function getHealth() {
  return apiRequest<{ status: string }>('/actuator/health');
}
