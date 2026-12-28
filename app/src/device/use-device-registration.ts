import { useEffect } from 'react';

import { ApiError } from '@/api/client';
import { registerDevice } from '@/api/devices';
import { getToken } from '@/auth/token-store';
import { getInstallId, saveDeviceId } from '@/device/device-store';

const RETRY_MS = 5_000;

// 로그인한 뒤의 화면이 열릴 때마다 이 폰을 서버에 등록. 로그인한 직후와 앱을 다시 켰을 때 모두 해당
// 서버에 연결하지 못하면 등록될 때까지 다시 시도
export function useDeviceRegistration() {
  useEffect(() => {
    let isActive = true;
    let timer: ReturnType<typeof setTimeout> | undefined;

    async function register() {
      const token = getToken();
      try {
        const { deviceId } = await registerDevice(getInstallId());
        // 답을 기다리는 동안 로그아웃되거나 다른 계정으로 로그인했으면 저장하지 않음
        if (isActive && getToken() === token) {
          saveDeviceId(deviceId);
        }
      } catch (error) {
        if (isActive && canRetry(error)) {
          timer = setTimeout(register, RETRY_MS);
        } else if (isActive) {
          console.warn('기기를 등록하지 못함:', error instanceof Error ? error.message : error);
        }
      }
    }

    register();
    return () => {
      isActive = false;
      clearTimeout(timer);
    };
  }, []);
}

// 응답을 받지 못했거나 서버에 문제가 있을 때만 다시 시도. 요청이 잘못됐으면 다시 보내도 결과가 같음
function canRetry(error: unknown): boolean {
  if (!(error instanceof ApiError) || error.code === 'APP_API_URL_MISSING') {
    return false;
  }
  return error.status === null || error.status >= 500;
}
