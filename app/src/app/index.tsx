import { Redirect } from 'expo-router';

// 앱의 시작 주소. 저장한 토큰이 있으면 채팅, 없으면 로그인으로 이동
export default function Index() {
  // TODO 빈칸 2: 토큰이 있으면 채팅으로 보내기. 아래 return 줄은 지우지 않고 그 위에 쓰기
  //   1) getToken()을 불러 token에 담기. '@/auth/token-store'에서 import하기
  //   2) if로 token이 null이 아닌지 확인하고, 맞으면 '/chat'으로 가는 Redirect를 return하기
  //   Java의 if (token != null) { return ...; }와 같음. 여기서는 != 대신 !== 사용
  return <Redirect href="/login" />;
}
