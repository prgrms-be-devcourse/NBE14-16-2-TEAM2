import { Redirect } from 'expo-router';

import { getToken } from '@/auth/token-store';

// 앱의 시작 주소. 저장한 토큰이 있으면 채팅, 없으면 로그인으로 이동
export default function Index() {
  if (getToken() !== null) {
    return <Redirect href="/chat" />;
  }
  return <Redirect href="/login" />;
}
