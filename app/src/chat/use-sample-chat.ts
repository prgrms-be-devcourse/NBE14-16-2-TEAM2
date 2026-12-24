import { useReducer } from 'react';

import type { Decision, Message } from '@/chat/messages';
import { SAMPLE_MESSAGES, SAMPLE_RESULT } from '@/chat/sample-messages';

// 지금 승인을 기다리는 제안. 서버의 activeTasks에서 받을 값과 같은 역할
type ActivePlan = { taskId: number; planVersion: number };

type ChatState = {
  messages: Message[];
  activePlan: ActivePlan | null;
};

type ChatAction =
  | { type: 'SEND'; content: string; createdAt: string }
  | ({ type: 'DECIDE'; decision: Decision; createdAt: string } & ActivePlan);

// 서버 없이 채팅을 흉내 냄. 대화 조회, 요청, 승인 API를 연결하면 삭제
export function useSampleChat() {
  const [state, dispatch] = useReducer(chatReducer, {
    messages: SAMPLE_MESSAGES,
    activePlan: { taskId: 35, planVersion: 1 },
  });

  function send(content: string) {
    dispatch({ type: 'SEND', content, createdAt: new Date().toISOString() });
  }

  function decide(taskId: number, decision: Decision, planVersion: number) {
    dispatch({ type: 'DECIDE', taskId, decision, planVersion, createdAt: new Date().toISOString() });
  }

  return { ...state, send, decide };
}

function chatReducer(state: ChatState, action: ChatAction): ChatState {
  const { messages, activePlan } = state;
  const { createdAt } = action;
  const last = messages[messages.length - 1];
  const id = last.id + 1;

  if (action.type === 'SEND') {
    const taskId = last.taskId + 1;
    return {
      ...state,
      messages: [
        ...messages,
        { id, taskId, role: 'USER', type: 'TEXT', content: action.content, payload: null, createdAt },
        {
          id: id + 1,
          taskId,
          role: 'AGENT',
          type: 'TEXT',
          content: '가짜 답장이에요. 서버를 연결하면 진짜로 답할게요.',
          payload: null,
          createdAt,
        },
      ],
    };
  }

  const { taskId, planVersion, decision } = action;
  // 기다리는 제안이 아니면 무시. 버튼을 빠르게 두 번 눌러도 한 번만 처리됨
  if (activePlan?.taskId !== taskId || activePlan.planVersion !== planVersion) {
    return state;
  }
  const answer: Message =
    decision === 'APPROVE'
      ? { ...SAMPLE_RESULT, id, taskId, createdAt }
      : { id, taskId, role: 'AGENT', type: 'TEXT', content: '신청하지 않았어요.', payload: null, createdAt };
  return { messages: [...messages, answer], activePlan: null };
}
