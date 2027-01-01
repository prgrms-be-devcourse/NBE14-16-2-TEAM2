import { useFocusEffect } from 'expo-router';
import { useCallback, useEffect, useState } from 'react';
import { AppState } from 'react-native';

import { ApiError } from '@/api/client';
import type { Conversation } from '@/api/messages';
import { resumeTask } from '@/api/tasks';
import { createTaskResumer, type ResumeState } from '@/chat/task-resumer';
import { getDeviceId } from '@/device/device-store';

// 멈춘 작업 이어서 하기. 언제 저절로 요청하는지는 task-resumer에 있음
// refresh와 isStopped는 바뀌지 않는 함수여야 함
export function useTaskResume(
  conversation: Conversation | null,
  refresh: (onFresh?: () => void) => void,
  isStopped: (taskId: number, activeTasks: Conversation['activeTasks']) => boolean,
) {
  const [resumeStates, setResumeStates] = useState<ReadonlyMap<number, ResumeState>>(new Map());
  const [resumer] = useState(() =>
    createTaskResumer({
      getDeviceId,
      resume: resumeTask,
      refresh,
      toMessage: (cause) =>
        cause instanceof ApiError ? cause.message : '알 수 없는 오류가 발생했어요.',
      onChange: setResumeStates,
    }),
  );

  useFocusEffect(
    useCallback(() => {
      resumer.open();
      const subscription = AppState.addEventListener('change', (state) => {
        if (state === 'active') {
          resumer.open();
        }
      });
      return () => subscription.remove();
    }, [resumer]),
  );

  // 열기 전에 받아 둔 대화가 아니라, 연 뒤에 새로 받은 대화로 판단
  useEffect(() => {
    if (conversation !== null) {
      const { activeTasks } = conversation;
      resumer.requestStalled(activeTasks, (taskId) => isStopped(taskId, activeTasks));
    }
  }, [conversation, isStopped, resumer]);

  return { resumeStates, resume: resumer.request };
}
