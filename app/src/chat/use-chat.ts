import { useFocusEffect } from 'expo-router';
import { useCallback, useState } from 'react';
import { AppState } from 'react-native';

import { ApiError } from '@/api/client';
import { getConversation, type Conversation } from '@/api/messages';
import { createChatPoller } from '@/chat/chat-poller';

// 서버의 대화. 채팅 화면이 보이는 동안 조회하고, 다시 조회하는 규칙은 chat-poller에 있음
export function useChat() {
  const [conversation, setConversation] = useState<Conversation | null>(null); // 처음 조회하기 전에는 null
  const [error, setError] = useState<string | null>(null);

  const [poller] = useState(() =>
    createChatPoller({
      load: getConversation,
      isActive: () => AppState.currentState === 'active',
      onLoaded: (next) => {
        setConversation(next);
        setError(null);
      },
      // 보던 대화는 그대로 두고 이유만 표시
      onFailed: (cause) =>
        setError(cause instanceof ApiError ? cause.message : '알 수 없는 오류가 발생했어요.'),
    }),
  );

  useFocusEffect(
    useCallback(() => {
      poller.start();
      // 앱이 뒤로 가면 멈추고, 다시 앞으로 오면 이어서 조회
      const subscription = AppState.addEventListener('change', () => poller.refresh());
      return () => {
        poller.stop();
        subscription.remove();
      };
    }, [poller]),
  );

  return { conversation, error, refresh: poller.refresh };
}
