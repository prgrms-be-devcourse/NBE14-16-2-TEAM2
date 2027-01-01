import type { ActiveTask } from '@/api/messages';

// stopping: 서버에 취소를 요청하는 중이거나 취소됨, failed: 취소하지 못했거나 취소됐는지 모름
export type StopState = 'stopping' | 'failed';

// 사용자가 [멈춤]을 누른 작업. 서버의 답을 기다리지 않고 누른 즉시 새 명령을 막음
// 취소에 실패해도 계속 막음. 사용자가 다시 멈추거나 이어서 하기를 고를 때까지 앱이 마음대로 진행하지 않음
export function createTaskStops(onChange: (states: ReadonlyMap<number, StopState>) => void) {
  const states = new Map<number, StopState>();

  function set(taskId: number, state: StopState) {
    states.set(taskId, state);
    onChange(new Map(states));
  }

  return {
    // 취소를 요청해도 되면 true. 이미 요청하는 중이면 false
    start(taskId: number): boolean {
      if (states.get(taskId) === 'stopping') {
        return false;
      }
      set(taskId, 'stopping');
      return true;
    },
    fail(taskId: number) {
      set(taskId, 'failed');
    },
    // 사용자가 이어서 하기를 고름
    release(taskId: number) {
      if (states.delete(taskId)) {
        onChange(new Map(states));
      }
    },
    // 이 작업의 명령을 막아야 하는지
    // 취소된 작업에는 이미 보낸 쓰기가 반영됐는지 확인하는 읽기만 오므로 막지 않음 (공통 계약 03)
    isStopped(taskId: number, activeTasks: ActiveTask[]): boolean {
      const isCanceled = activeTasks.some(
        (task) => task.taskId === taskId && task.status === 'CANCELED',
      );
      return states.has(taskId) && !isCanceled;
    },
  };
}
