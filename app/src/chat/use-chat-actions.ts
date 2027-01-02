import { randomUUID } from 'expo-crypto';
import { useCallback, useEffect, useState } from 'react';

import { ApiError } from '@/api/client';
import type { Conversation } from '@/api/messages';
import { answerCard, cancelTask, createTask, decideTask, type Answer } from '@/api/tasks';
import { isOutdated, isUnclear } from '@/chat/action-failure';
import { isReflected, toRequest, type Sent } from '@/chat/is-reflected';
import type { Decision } from '@/chat/messages';
import { createPlanLocks, toAnswerKey, toPlanKey } from '@/chat/plan-locks';
import { createRequestKeys } from '@/chat/request-key';
import { stopRecords } from '@/chat/stop-store';
import { createTaskStops, toSavedStates, type StopStates } from '@/chat/task-stops';
import { getDeviceId } from '@/device/device-store';

// done: 서버가 받음, failed: 반영되지 않음, stale: 최신 대화를 봐야 알 수 있음
type Outcome = 'done' | 'failed' | 'stale';

type Refresh = (onFresh?: () => void) => void;

// unclear: 응답을 받지 못한 것. 대화에 반영된 것을 확인하면 문구를 숨김
// text: 사용자가 닫으면 null. 닫아도 unclear는 남겨, 반영되면 입력칸에 남은 같은 글을 지움
type Failure = { text: string | null; unclear: Sent | null };

// 요청 보내기, 승인·거절, 카드에 답하기, 멈추기. 실패해도 자동으로 다시 보내지 않고, 사용자가 대화를 보고 다시 누름
export function useChatActions(conversation: Conversation | null, refresh: Refresh) {
  const [failure, setFailure] = useState<Failure | null>(null);
  const [requestKeys] = useState(() => createRequestKeys<Sent>(randomUUID));
  const [lockedCards, setLockedCards] = useState<ReadonlySet<string>>(new Set());
  const [cardLocks] = useState(() => createPlanLocks(setLockedCards));
  const [stopStates, setStopStates] = useState<StopStates>(() => toSavedStates(stopRecords));
  const [stops] = useState(() => createTaskStops(stopStates, stopRecords, setStopStates));

  // 문구를 닫았거나 그 뒤에 다른 요청을 보냈어도, 반영된 요청은 모두 끝난 것으로 처리
  useEffect(() => {
    if (conversation !== null) {
      requestKeys.forget((sent) => isReflected(sent, conversation));
      stops.forgetEnded(conversation);
    }
  }, [conversation, requestKeys, stops]);

  // content는 같은 요청인지 비교할 글자
  const run = useCallback(
    async (
      content: string,
      sent: Sent,
      call: (key: string) => Promise<unknown>,
    ): Promise<Outcome> => {
      const request = requestKeys.start(content);
      setFailure(null);
      try {
        await call(request.key);
        requestKeys.finish(request, null);
        return 'done';
      } catch (cause) {
        const status = cause instanceof ApiError ? cause.status : null;
        const message = cause instanceof ApiError ? cause.message : '알 수 없는 오류가 발생했어요.';
        requestKeys.finish(request, isUnclear(status) ? sent : null);
        setFailure(
          isUnclear(status)
            ? { text: `${message}\n대화에 반영되지 않았으면 다시 눌러 주세요.`, unclear: sent }
            : { text: message, unclear: null },
        );
        return isOutdated(status) || isUnclear(status) ? 'stale' : 'failed';
      }
    },
    [requestKeys],
  );

  // Device-Id가 필요한 요청. 폰을 등록하기 전에는 보내지 않음
  const runOnDevice = useCallback(
    async (
      content: string,
      sent: Sent,
      call: (deviceId: number, key: string) => Promise<unknown>,
    ): Promise<Outcome> => {
      const deviceId = getDeviceId();
      if (deviceId === null) {
        setFailure({
          text: '이 폰을 서버에 등록하는 중이에요. 잠시 뒤에 다시 눌러 주세요.',
          unclear: null,
        });
        return 'failed';
      }
      return run(content, sent, (key) => call(deviceId, key));
    },
    [run],
  );

  // 성공하면 true
  const send = useCallback(
    async (text: string) => {
      const sent = toRequest(text, conversation);
      if (sent === null) {
        setFailure({ text: '대화를 불러온 뒤에 보낼 수 있어요.', unclear: null });
        return false;
      }
      const outcome = await runOnDevice(`send ${text}`, sent, (deviceId, key) =>
        createTask(deviceId, key, text),
      );
      if (outcome !== 'failed') {
        refresh();
      }
      return outcome === 'done';
    },
    [conversation, refresh, runOnDevice],
  );

  // 누른 카드의 잠금을 결과에 맞게 처리
  const settle = useCallback(
    (cardKey: string, outcome: Outcome) => {
      if (outcome === 'done') {
        refresh(); // 이 카드는 끝났으므로 잠근 채로 둠
      } else if (outcome === 'stale') {
        // 최신 대화를 받은 뒤에만 다시 누를 수 있음. 조회에 실패하는 동안에는 잠가 둠 (공통 계약 03)
        refresh(() => cardLocks.unlock(cardKey));
      } else {
        cardLocks.unlock(cardKey);
      }
    },
    [cardLocks, refresh],
  );

  const decide = useCallback(
    async (taskId: number, decision: Decision, planVersion: number) => {
      const cardKey = toPlanKey(taskId, planVersion);
      if (!cardLocks.lock(cardKey)) {
        return;
      }
      const outcome = await runOnDevice(
        `${decision} ${taskId} ${planVersion}`,
        { type: 'DECISION', taskId, planVersion },
        (deviceId, key) => decideTask(deviceId, key, taskId, decision, planVersion),
      );
      settle(cardKey, outcome);
    },
    [cardLocks, runOnDevice, settle],
  );

  // 성공하면 true
  const answer = useCallback(
    async (taskId: number, messageId: number, content: Answer) => {
      const cardKey = toAnswerKey(messageId);
      if (!cardLocks.lock(cardKey)) {
        setFailure({
          text: '앞에 보낸 답을 확인하는 중이에요. 잠시 뒤에 다시 보내 주세요.',
          unclear: { type: 'ANSWER', taskId, messageId, text: null },
        });
        return false;
      }
      const outcome = await runOnDevice(
        `answer ${messageId} ${JSON.stringify(content)}`,
        { type: 'ANSWER', taskId, messageId, text: 'text' in content ? content.text : null },
        (deviceId, key) => answerCard(deviceId, key, taskId, messageId, content),
      );
      settle(cardKey, outcome);
      return outcome === 'done';
    },
    [cardLocks, runOnDevice, settle],
  );

  // 누른 즉시 이 폰의 새 명령을 막고, 서버에도 취소를 요청
  const stop = useCallback(
    async (taskId: number) => {
      if (!stops.start(taskId)) {
        return;
      }
      const outcome = await run(`cancel ${taskId}`, { type: 'CANCEL', taskId }, (key) =>
        cancelTask(key, taskId),
      );
      if (outcome !== 'done') {
        stops.fail(taskId);
      }
      refresh();
    },
    [refresh, run, stops],
  );

  const clearError = useCallback(
    () => setFailure((previous) => previous && { ...previous, text: null }),
    [],
  );

  // 응답은 받지 못했지만 대화에 반영된 것을 확인한 것
  const unclear = failure?.unclear ?? null;
  const settled =
    unclear !== null && conversation !== null && isReflected(unclear, conversation) ? unclear : null;

  return {
    error: failure === null || settled !== null ? null : failure.text,
    reflectedText: settled === null || !('text' in settled) ? null : settled.text,
    clearError,
    lockedCards,
    send,
    decide,
    answer,
    stop,
    stopStates,
    stops,
  };
}
