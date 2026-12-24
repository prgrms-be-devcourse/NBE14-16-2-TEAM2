import type { Message } from '@/chat/messages';

// 서버 없이 화면을 만들 때 쓰는 가짜 대화. 카드 내용은 docs/contracts/fixtures.json의 예시와 같음
// 대화 조회 API를 연결하면 삭제
export const SAMPLE_MESSAGES: Message[] = [
  {
    id: 98,
    taskId: 35,
    role: 'USER',
    type: 'TEXT',
    content: '백엔드 모임 신청해 줘',
    payload: null,
    createdAt: '2027-01-05T09:00:00+09:00',
  },
  {
    id: 99,
    taskId: 35,
    role: 'AGENT',
    type: 'QUESTION', // 아직 카드를 만들지 않은 종류. content만 표시
    content: '언제 참석할까요?',
    payload: { options: [{ id: '1', label: '1월 10일' }] },
    createdAt: '2027-01-05T09:00:20+09:00',
  },
  {
    id: 100,
    taskId: 35,
    role: 'USER',
    type: 'TEXT',
    content: '1월 10일',
    payload: null,
    createdAt: '2027-01-05T09:00:40+09:00',
  },
  {
    id: 101,
    taskId: 35,
    role: 'AGENT',
    type: 'PLAN',
    content: '이렇게 신청할까요?',
    payload: {
      planVersion: 1,
      siteOrigin: 'https://example.com',
      targetUrl: 'https://example.com/meetup/apply',
      title: '백엔드 모임 신청',
      fields: [
        { label: '이름', value: '김민수' },
        { label: '참석 날짜', value: '1월 10일' },
      ],
      reason: '신청 마감 전',
      target: '백엔드 모임 신청',
    },
    createdAt: '2027-01-05T09:01:00+09:00',
  },
];

// 승인하면 보여 줄 가짜 결과
export const SAMPLE_RESULT: Message = {
  id: 102,
  taskId: 35,
  role: 'AGENT',
  type: 'RESULT',
  content: '신청 내역에서 반영 확인',
  payload: {
    planVersion: 1,
    siteOrigin: 'https://example.com',
    targetUrl: 'https://example.com/meetup/apply',
    status: 'DONE',
    title: '백엔드 모임 신청 완료',
    fields: [
      { label: '이름', value: '김민수' },
      { label: '참석 날짜', value: '1월 10일' },
    ],
  },
  createdAt: '2027-01-05T09:02:00+09:00',
};
