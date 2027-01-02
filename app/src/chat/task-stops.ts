import type { ActiveTask, Conversation } from '@/api/messages';
import type { Command } from '@/browser/page-script';

// stopping: 서버에 취소를 요청하는 중이거나 취소됨, failed: 취소하지 못했거나 취소됐는지 모름
export type StopState = 'stopping' | 'failed';

export type StopStates = ReadonlyMap<number, StopState>;

// 폰에 남기는 기록. 취소에 실패한 채 앱을 껐다 켜도 멈춘 작업이 저절로 진행되지 않게 함
export type StopRecords = {
  findAll: () => number[];
  save: (taskId: number) => void;
  remove: (taskId: number) => void;
};

// 앱을 껐다 켰으면 취소됐는지 모르므로, 저장한 작업은 모두 failed로 시작
export function toSavedStates(records: StopRecords): StopStates {
  return new Map(records.findAll().map((taskId) => [taskId, 'failed']));
}

// 사용자가 [멈춤]을 누른 작업. 서버의 답을 기다리지 않고 누른 즉시 새 명령을 막음
// 취소에 실패해도 계속 막음. 사용자가 다시 멈추거나 이어서 하기를 고를 때까지 앱이 마음대로 진행하지 않음
export function createTaskStops(
  initialStates: StopStates,
  records: StopRecords,
  onChange: (states: StopStates) => void,
) {
  const states = new Map(initialStates);

  function set(taskId: number, state: StopState) {
    states.set(taskId, state);
    onChange(new Map(states));
  }

  // 취소된 작업에는 이미 보낸 쓰기가 반영됐는지 확인하는 읽기가 올 수 있음 (공통 계약 03)
  function isStopped(taskId: number, activeTasks: ActiveTask[]): boolean {
    const isCanceled = activeTasks.some(
      (task) => task.taskId === taskId && task.status === 'CANCELED',
    );
    return states.has(taskId) && !isCanceled;
  }

  return {
    // 취소를 요청해도 되면 true. 이미 요청하는 중이면 false
    start(taskId: number): boolean {
      if (states.get(taskId) === 'stopping') {
        return false;
      }
      set(taskId, 'stopping');
      records.save(taskId);
      return true;
    },
    fail(taskId: number) {
      set(taskId, 'failed');
    },
    // 사용자가 이어서 하기를 고름
    release(taskId: number) {
      records.remove(taskId);
      if (states.delete(taskId)) {
        onChange(new Map(states));
      }
    },
    // 최신 대화에서 끝난 것을 확인한 작업은 폰에 남긴 기록을 지움
    // 다른 계정으로 로그인했으면 목록에 없어도 끝난 것이 아니므로, 이 대화에 메시지가 있는 작업만 지움
    // 메모리에서는 지우지 않음. 끝나기 전에 가져온 명령이 아직 실행을 기다리고 있을 수 있음
    forgetEnded({ messages, activeTasks }: Conversation) {
      for (const taskId of states.keys()) {
        const isActive = activeTasks.some((task) => task.taskId === taskId);
        if (!isActive && messages.some((message) => message.taskId === taskId)) {
          records.remove(taskId);
        }
      }
    },
    // 이 작업을 진행하지 않아야 하는지
    isStopped,
    // 이 명령을 실행하지 않아야 하는지. 취소된 작업이면 확인용 READ만 실행
    isCommandStopped(
      { taskId, type }: Pick<Command, 'taskId' | 'type'>,
      activeTasks: ActiveTask[],
    ): boolean {
      return type === 'READ' ? isStopped(taskId, activeTasks) : states.has(taskId);
    },
  };
}

export type TaskStops = ReturnType<typeof createTaskStops>;
