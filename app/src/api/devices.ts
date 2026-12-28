import { apiRequest } from '@/api/client';

type RegisteredDevice = { deviceId: number };

// 이 폰을 서버에 등록하고 기기 번호를 받음. 같은 installId로 다시 등록해도 번호는 그대로
export async function registerDevice(installId: string): Promise<RegisteredDevice> {
  return apiRequest<RegisteredDevice>('/api/devices', {
    method: 'PUT',
    body: { installId, pushToken: null },
  });
}
