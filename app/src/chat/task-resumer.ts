import type { ActiveTask } from '@/api/messages';

// 이어서 하는 중이면 error가 null, 실패했으면 이유
export type ResumeState = { error: string | null };

type TaskResumerDeps = {
  getDeviceId: () => number | null;
  resume: (deviceId: number, taskId: number) => Promise<unknown>;
  refresh: (onFresh?: () => void) => void; // 대화를 다시 조회
  toMessage: (cause: unknown) => string;
  onChange: (states: ReadonlyMap<number, ResumeState>) => void;
};

// 앱이 응답하지 않아 멈춘 작업(AWAITING_APP)을 이어서 하기
// 앱을 열 때마다 작업마다 한 번만 저절로 요청함. 열려 있는 동안 또 멈추면 같은 이유로 되풀이될 수 있어 사용자가 누르게 함
export function createTaskResumer({ getDeviceId, resume, refresh, toMessage, onChange }: TaskResumerDeps) {
  const states = new Map<number, ResumeState>();
  let attempted = new Set<number>(); // 앱을 연 뒤에 요청한 작업

  function set(taskId: number, state: ResumeState | null) {
    if (state === null) {
      states.delete(taskId);
    } else {
      states.set(taskId, state);
    }
    onChange(new Map(states));
  }

  // 같은 요청이 여러 번 가도 서버는 한 번만 이어서 하므로, 응답을 받지 못했으면 다시 눌러도 됨
  async function request(taskId: number) {
    if (states.get(taskId)?.error === null) {
      return;
    }
    const deviceId = getDeviceId();
    if (deviceId === null) {
      set(taskId, { error: '이 폰을 서버에 등록하는 중이에요. 잠시 뒤에 다시 눌러 주세요.' });
      return;
    }
    attempted.add(taskId);
    set(taskId, { error: null });
    try {
      await resume(deviceId, taskId);
      refresh(() => set(taskId, null)); // 최신 상태를 받기 전에 버튼이 다시 켜지지 않게 함
    } catch (cause) {
      set(taskId, { error: toMessage(cause) });
      refresh(); // 이미 끝났거나 답을 기다리는 작업이면 화면이 오래된 것
    }
  }

  return {
    request,
    // 화면이 열리거나 앱이 다시 앞으로 왔을 때
    open() {
      attempted = new Set();
    },
    // 최신 대화를 받을 때마다 부름. isStopped: 사용자가 멈춘 작업은 저절로 이어서 하지 않음
    async requestStalled(activeTasks: ActiveTask[], isStopped: (taskId: number) => boolean) {
      // 다시 진행된 작업의 실패 이유는 지움. 남겨 두면 다음에 멈췄을 때 예전 이유가 보임
      for (const [taskId, { error }] of states) {
        const isStalled = activeTasks.some(
          (task) => task.taskId === taskId && task.status === 'AWAITING_APP',
        );
        if (error !== null && !isStalled) {
          set(taskId, null);
        }
      }
      const stalled = activeTasks.filter(
        ({ taskId, status }) =>
          status === 'AWAITING_APP' && !attempted.has(taskId) && !isStopped(taskId),
      );
      await Promise.all(stalled.map(({ taskId }) => request(taskId)));
    },
  };
}
