import { useFocusEffect } from 'expo-router';
import { useCallback, useEffect, useRef, useState } from 'react';
import { AppState } from 'react-native';

import { claimCommand, sendCommandResult } from '@/api/browser-commands';
import { ApiError } from '@/api/client';
import { getActiveTasks, type ActiveTask } from '@/api/messages';
import type { CommandPermission, ExecutionResult } from '@/browser/check-command';
import { createCommandLoop } from '@/browser/command-loop';
import { mayHaveCommand, toPermission } from '@/browser/command-permission';
import { clearSavedResult, findSavedResult, removeOldRecords } from '@/browser/command-store';
import type { Command } from '@/browser/page-script';
import { getDeviceId } from '@/device/device-store';

const TICK_MS = 1_000;

type Execute = (
  command: Command,
  getPermission: () => Promise<CommandPermission>,
) => Promise<ExecutionResult>;

// 채팅 탭이 보이고 앱이 앞에 있는 동안 서버의 명령을 하나씩 실행. 지금 하는 일을 돌려줌
// closePage와 executeCommand는 바뀌지 않는 함수여야 함. 바뀌면 처음부터 다시 시작함
export function useCommandLoop(
  executeCommand: Execute,
  activeTasks: ActiveTask[],
  closePage: () => void,
): string {
  const [status, setStatus] = useState('서버에 연결하는 중이에요.');

  const activeTasksRef = useRef(activeTasks);
  useEffect(() => {
    activeTasksRef.current = activeTasks;
  }, [activeTasks]);

  const isFocusedRef = useRef(false);
  useFocusEffect(
    useCallback(() => {
      isFocusedRef.current = true;
      return () => {
        isFocusedRef.current = false;
      };
    }, []),
  );

  useEffect(() => {
    let isOpen = true;
    const isActive = () => isOpen && isFocusedRef.current && AppState.currentState === 'active';
    const showStatus = (next: string) => {
      if (isOpen) {
        setStatus(next);
      }
    };

    removeOldRecords();
    const tick = createCommandLoop({
      getDeviceId,
      getActiveTasks: () => activeTasksRef.current,
      mayHaveCommand,
      claim: claimCommand,
      execute: (command) => executeCommand(command, () => getPermission(command)),
      send: sendCommandResult,
      findUnsent: findSavedResult,
      clearSaved: clearSavedResult,
      isActive,
      closePage,
      onStatus: showStatus,
    });

    async function run() {
      while (isOpen) {
        if (isActive()) {
          try {
            await tick();
          } catch (error) {
            showStatus(error instanceof ApiError ? error.message : '알 수 없는 오류가 발생했어요.');
          }
        }
        await new Promise((resolve) => setTimeout(resolve, TICK_MS));
      }
    }

    run();
    return () => {
      isOpen = false;
    };
  }, [closePage, executeCommand]);

  return status;
}

// 쓰기는 실행하기 직전에 승인 상태를 다시 조회. 그사이 취소했을 수 있음
async function getPermission(command: Command): Promise<CommandPermission> {
  return toPermission(command.taskId, command.isWrite ? await getActiveTasks() : [], allowedOrigins());
}

// 허용한 사이트를 조회하는 API(HEDGEV2-27)가 생기기 전까지 연습용 사이트만 허용
function allowedOrigins(): string[] {
  const practiceUrl = process.env.EXPO_PUBLIC_PRACTICE_URL;
  return practiceUrl ? [new URL(practiceUrl).origin] : [];
}
