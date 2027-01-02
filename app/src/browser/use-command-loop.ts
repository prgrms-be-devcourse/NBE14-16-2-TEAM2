import { useFocusEffect } from 'expo-router';
import { useCallback, useEffect, useRef, useState } from 'react';
import { AppState } from 'react-native';

import { claimCommand, sendCommandResult } from '@/api/browser-commands';
import { ApiError } from '@/api/client';
import { getActiveTasks, type ActiveTask } from '@/api/messages';
import { getAllowedSites } from '@/api/sites';
import type { CommandPermission, ExecutionResult } from '@/browser/check-command';
import { createCommandLoop } from '@/browser/command-loop';
import { fetchPermission, mayHaveCommand } from '@/browser/command-permission';
import { clearSavedResult, findSavedResult, removeOldRecords } from '@/browser/command-store';
import type { Command } from '@/browser/page-script';
import type { TaskStops } from '@/chat/task-stops';
import { getDeviceId } from '@/device/device-store';

const TICK_MS = 1_000;

type Execute = (
  command: Command,
  getPermission: () => Promise<CommandPermission>,
) => Promise<ExecutionResult>;

// 채팅 탭이 보이고 앱이 앞에 있는 동안 서버의 명령을 하나씩 실행. 지금 하는 일을 돌려줌
// closePage, executeCommand, stops는 바뀌지 않는 값이어야 함. 바뀌면 처음부터 다시 시작함
export function useCommandLoop(
  executeCommand: Execute,
  activeTasks: ActiveTask[],
  closePage: () => void,
  stops: TaskStops,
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

    const isCommandStopped = (command: Command) =>
      stops.isCommandStopped(command, activeTasksRef.current);

    removeOldRecords();
    const tick = createCommandLoop({
      getDeviceId,
      getActiveTasks: () => activeTasksRef.current,
      mayHaveCommand,
      isStopped: (taskId) => stops.isStopped(taskId, activeTasksRef.current),
      isCommandStopped,
      claim: claimCommand,
      execute: (command) =>
        executeCommand(command, () =>
          fetchPermission(command, { getActiveTasks, getAllowedSites, isCommandStopped }),
        ),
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
  }, [closePage, executeCommand, stops]);

  return status;
}
