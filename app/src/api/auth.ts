import { apiRequest } from '@/api/client';

// 비밀번호와 토큰은 console.log로 남기지 않음

// 가입만 하고 토큰은 받지 못함. 이어서 logIn을 불러야 함
export function signUp(email: string, password: string) {
  return apiRequest<{ id: number; email: string }>('/api/auth/signup', {
    method: 'POST',
    body: { email, password },
    withToken: false,
  });
}

// 성공하면 토큰을 받음. 이메일이나 비밀번호가 틀리면 ApiError 발생
export function logIn(email: string, password: string) {
  return apiRequest<{ accessToken: string }>('/api/auth/login', {
    method: 'POST',
    body: { email, password },
    withToken: false,
  });
}
