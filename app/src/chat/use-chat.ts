import { useFocusEffect } from 'expo-router';
import { useCallback, useState } from 'react';
import { AppState } from 'react-native';

import { ApiError } from '@/api/client';
import { getConversation, type Conversation } from '@/api/messages';

const POLL_MS = 2_000;

// 서버의 대화. 채팅 화면을 열 때 조회하고, 진행 중인 작업이 있는 동안 2초마다 다시 조회
export function useChat() {
  const [conversation, setConversation] = useState<Conversation | null>(null); // 처음 조회하기 전에는 null
  const [error, setError] = useState<string | null>(null);
  const [refreshCount, setRefreshCount] = useState(0);

  useFocusEffect(
    useCallback(() => {
      let isOpen = true;
      let isLoading = false;
      let hasActiveTask = false;
      let timer: ReturnType<typeof setTimeout> | undefined;

      async function load() {
        // 앱이 뒤에 있으면 멈춤. 다시 앞으로 오면 아래의 AppState가 이어서 조회
        if (isLoading || AppState.currentState !== 'active') {
          return;
        }
        clearTimeout(timer);
        isLoading = true;
        try {
          const next = await getConversation();
          if (!isOpen) {
            return;
          }
          hasActiveTask = next.activeTasks.length > 0;
          setConversation(next);
          setError(null);
        } catch (cause) {
          if (!isOpen) {
            return;
          }
          // 보던 대화는 그대로 두고 이유만 표시
          setError(cause instanceof ApiError ? cause.message : '알 수 없는 오류가 발생했어요.');
        } finally {
          isLoading = false;
        }
        // 조회가 끝난 뒤에 다음 조회를 예약. 서버가 느려도 요청이 쌓이지 않음
        if (hasActiveTask) {
          timer = setTimeout(load, POLL_MS);
        }
      }

      load();
      const subscription = AppState.addEventListener('change', load);
      return () => {
        isOpen = false;
        clearTimeout(timer);
        subscription.remove();
      };
      // refreshCount가 바뀌면 처음부터 다시 조회
      // eslint-disable-next-line react-hooks/exhaustive-deps
    }, [refreshCount]),
  );

  const refresh = useCallback(() => setRefreshCount((count) => count + 1), []);

  return { conversation, error, refresh };
}
