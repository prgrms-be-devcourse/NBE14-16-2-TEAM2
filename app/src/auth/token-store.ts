import * as SecureStore from 'expo-secure-store';

// 로그인 토큰을 폰에 암호화해 저장. 토큰은 console.log로 남기지 않음
const TOKEN_KEY = 'accessToken';

export function saveToken(token: string) {
  SecureStore.setItem(TOKEN_KEY, token);
}

// 저장한 토큰이 없으면 null. 읽지 못해도 다시 로그인하면 되므로 null로 처리
export function getToken(): string | null {
  try {
    return SecureStore.getItem(TOKEN_KEY);
  } catch {
    return null;
  }
}

export async function clearToken() {
  await SecureStore.deleteItemAsync(TOKEN_KEY);
}
