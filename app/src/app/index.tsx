import { Redirect } from 'expo-router';

// 앱의 시작 주소. 로그인 기능이 생기면 토큰 유무에 따라 채팅 또는 로그인으로 분기
export default function Index() {
  return <Redirect href="/login" />;
}
