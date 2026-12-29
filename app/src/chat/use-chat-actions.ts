import { randomUUID } from 'expo-crypto';
import { useCallback, useState } from 'react';

import { ApiError } from '@/api/client';
import { createTask, decideTask } from '@/api/tasks';
import { isOutdated, isUnclear } from '@/chat/action-failure';
import type { Decision } from '@/chat/messages';
import { createPlanLocks, toPlanKey } from '@/chat/plan-locks';
import { createRequestKeys } from '@/chat/request-key';
import { getDeviceId } from '@/device/device-store';

// done: 서버가 받음, failed: 반영되지 않음, stale: 최신 대화를 봐야 알 수 있음
type Outcome = 'done' | 'failed' | 'stale';

type Refresh = (onFresh?: () => void) => void;

// 요청 보내기와 승인·거절. 실패해도 자동으로 다시 보내지 않고, 사용자가 대화를 보고 다시 누름
export function useChatActions(refresh: Refresh) {
  const [error, setError] = useState<string | null>(null);
  const [requestKeys] = useState(() => createRequestKeys(randomUUID));
  const [lockedPlans, setLockedPlans] = useState<ReadonlySet<string>>(new Set());
  const [planLocks] = useState(() => createPlanLocks(setLockedPlans));

  // content는 같은 요청인지 비교할 글자
  const run = useCallback(
    async (
      content: string,
      call: (deviceId: number, key: string) => Promise<unknown>,
    ): Promise<Outcome> => {
      const deviceId = getDeviceId();
      if (deviceId === null) {
        setError('이 폰을 서버에 등록하는 중이에요. 잠시 뒤에 다시 눌러 주세요.');
        return 'failed';
      }
      const request = requestKeys.start(content);
      setError(null);
      try {
        await call(deviceId, request.key);
        requestKeys.finish(request, false);
        return 'done';
      } catch (cause) {
        const status = cause instanceof ApiError ? cause.status : null;
        const message = cause instanceof ApiError ? cause.message : '알 수 없는 오류가 발생했어요.';
        requestKeys.finish(request, isUnclear(status));
        setError(isUnclear(status) ? `${message}\n대화에 반영되지 않았으면 다시 눌러 주세요.` : message);
        return isOutdated(status) || isUnclear(status) ? 'stale' : 'failed';
      }
    },
    [requestKeys],
  );

  // 성공하면 true
  const send = useCallback(
    async (text: string) => {
      const outcome = await run(`send ${text}`, (deviceId, key) => createTask(deviceId, key, text));
      if (outcome !== 'failed') {
        refresh();
      }
      return outcome === 'done';
    },
    [refresh, run],
  );

  const decide = useCallback(
    async (taskId: number, decision: Decision, planVersion: number) => {
      const planKey = toPlanKey(taskId, planVersion);
      if (!planLocks.lock(planKey)) {
        return;
      }
      const outcome = await run(`${decision} ${taskId} ${planVersion}`, (deviceId, key) =>
        decideTask(deviceId, key, taskId, decision, planVersion),
      );
      if (outcome === 'done') {
        refresh(); // 이 제안은 끝났으므로 잠근 채로 둠
      } else if (outcome === 'stale') {
        // 최신 대화를 받은 뒤에만 다시 누를 수 있음. 조회에 실패하는 동안에는 잠가 둠 (공통 계약 03)
        refresh(() => planLocks.unlock(planKey));
      } else {
        planLocks.unlock(planKey);
      }
    },
    [planLocks, refresh, run],
  );

  const clearError = useCallback(() => setError(null), []);

  return { error, clearError, lockedPlans, send, decide };
}
