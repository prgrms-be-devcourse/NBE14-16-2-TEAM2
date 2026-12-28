import { randomUUID } from 'expo-crypto';
import * as SecureStore from 'expo-secure-store';

const INSTALL_ID_KEY = 'installId'; // 앱이 만드는 값. 이 폰에 설치한 앱을 구분
const DEVICE_ID_KEY = 'deviceId'; // 서버가 주는 번호. 요청의 Device-Id 헤더에 사용

// 처음 부를 때 한 번 만들고, 그 뒤로는 저장한 값을 그대로 사용
export function getInstallId(): string {
  const saved = SecureStore.getItem(INSTALL_ID_KEY);
  if (saved !== null) {
    return saved;
  }
  const installId = randomUUID();
  SecureStore.setItem(INSTALL_ID_KEY, installId);
  return installId;
}

export function saveDeviceId(deviceId: number) {
  SecureStore.setItem(DEVICE_ID_KEY, String(deviceId)); // 글자만 저장할 수 있음
}

// 아직 등록하지 않았으면 null. 읽지 못해도 다시 등록하면 되므로 null로 처리
export function getDeviceId(): number | null {
  try {
    const saved: string | null = SecureStore.getItem(DEVICE_ID_KEY);
    return saved === null ? null : Number(saved);
  } catch {
    return null;
  }
}

// 기기 번호는 사용자마다 다르므로, 다른 계정으로 로그인하기 전에 지움
export async function clearDeviceId() {
  await SecureStore.deleteItemAsync(DEVICE_ID_KEY);
}
