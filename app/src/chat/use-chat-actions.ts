import { randomUUID } from 'expo-crypto';
import { useCallback, useRef, useState } from 'react';

import { ApiError } from '@/api/client';
import { createTask, decideTask } from '@/api/tasks';
import { isOutdated, isUnclear } from '@/chat/action-failure';
import type { Decision } from '@/chat/messages';
import { toRequest, type SentRequest } from '@/chat/request-key';
import { getDeviceId } from '@/device/device-store';

type DecidedPlan = { taskId: number; planVersion: number };

// 요청 보내기와 승인·거절. 실패해도 자동으로 다시 보내지 않고, 사용자가 대화를 보고 다시 누름
export function useChatActions(refresh: () => void) {
  const [error, setError] = useState<string | null>(null);
  const [decided, setDecided] = useState<DecidedPlan | null>(null); // 이미 누른 제안. 실패하면 비움
  const unclearRef = useRef<SentRequest | null>(null); // 반영됐는지 모르는 마지막 요청

  // 성공하면 true. content는 같은 요청인지 비교할 글자
  const run = useCallback(
    async (content: string, call: (deviceId: number, key: string) => Promise<unknown>) => {
      const deviceId = getDeviceId();
      if (deviceId === null) {
        setError('이 폰을 서버에 등록하는 중이에요. 잠시 뒤에 다시 눌러 주세요.');
        return false;
      }
      const request = toRequest(unclearRef.current, content, randomUUID);
      setError(null);
      try {
        await call(deviceId, request.key);
        unclearRef.current = null;
        refresh();
        return true;
      } catch (cause) {
        const status = cause instanceof ApiError ? cause.status : null;
        const message = cause instanceof ApiError ? cause.message : '알 수 없는 오류가 발생했어요.';
        unclearRef.current = isUnclear(status) ? request : null;
        setError(isUnclear(status) ? `${message}\n대화에 반영되지 않았으면 다시 눌러 주세요.` : message);
        if (isOutdated(status) || isUnclear(status)) {
          refresh();
        }
        return false;
      }
    },
    [refresh],
  );

  const send = useCallback(
    (text: string) => run(`send ${text}`, (deviceId, key) => createTask(deviceId, key, text)),
    [run],
  );

  const decide = useCallback(
    async (taskId: number, decision: Decision, planVersion: number) => {
      setDecided({ taskId, planVersion });
      const isDone = await run(`${decision} ${taskId} ${planVersion}`, (deviceId, key) =>
        decideTask(deviceId, key, taskId, decision, planVersion),
      );
      if (!isDone) {
        setDecided(null);
      }
    },
    [run],
  );

  const clearError = useCallback(() => setError(null), []);

  return { error, clearError, decided, send, decide };
}
