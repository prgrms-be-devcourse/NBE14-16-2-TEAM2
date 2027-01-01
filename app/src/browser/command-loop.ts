import type { ActiveTask } from '@/api/messages';
import type { ExecutionResult } from '@/browser/check-command';
import type { Command } from '@/browser/page-script';

export type UnsentResult = { commandId: number; result: ExecutionResult };

export type CommandLoopDeps = {
  getDeviceId: () => number | null;
  getActiveTasks: () => ActiveTask[]; // 채팅이 마지막으로 조회한 작업
  mayHaveCommand: (task: ActiveTask) => boolean;
  isStopped: (taskId: number) => boolean; // 사용자가 멈춘 작업인지
  isCommandStopped: (command: Command) => boolean; // 사용자가 멈춰서 실행하지 않을 명령인지
  claim: (deviceId: number) => Promise<Command | null>;
  execute: (command: Command) => Promise<ExecutionResult>;
  send: (deviceId: number, commandId: number, result: ExecutionResult) => Promise<void>;
  findUnsent: () => UnsentResult | null; // 앱이 꺼지기 전에 보내지 못한 결과
  clearSaved: () => Promise<void>;
  isActive: () => boolean; // 화면이 열려 있고 앱이 앞에 있는지
  closePage: () => void;
  onStatus: (status: string) => void;
};

// 1초마다 부를 함수를 만듦. 한 번 부르면 명령을 하나까지 가져와 실행하고 결과를 보냄
// 앞의 결과를 보내기 전에는 다음 명령을 가져오지 않음
export function createCommandLoop(deps: CommandLoopDeps) {
  let unsent = deps.findUnsent();

  // 보내지 못하면 Error 발생. unsent가 남아 다음 차례에 같은 결과를 다시 보냄
  async function sendUnsent(deviceId: number) {
    if (!unsent) {
      return;
    }
    try {
      await deps.send(deviceId, unsent.commandId, unsent.result);
    } catch (error) {
      if (!isRejected(error)) {
        throw error;
      }
      // 서버에 다른 결과가 먼저 저장됐거나 이 사용자의 명령이 아님. 다시 보내도 같으므로 버림
    }
    unsent = null;
    await deps.clearSaved();
  }

  return async function tick() {
    const deviceId = deps.getDeviceId();
    if (deviceId === null) {
      deps.onStatus('이 폰을 서버에 등록하는 중이에요.');
      return;
    }
    await sendUnsent(deviceId);

    const tasks = deps.getActiveTasks();
    if (tasks.length === 0) {
      deps.closePage(); // 모두 끝나면 화면을 남겨 두지 않음. 승인을 기다리는 작업이 있으면 이어서 써야 하므로 둠
    }
    // 멈춘 작업만 있으면 가져오지도 않음. 가져온 쓰기는 서버가 실행됐을 수 있다고 봄
    if (!tasks.some((task) => deps.mayHaveCommand(task) && !deps.isStopped(task.taskId))) {
      deps.onStatus('진행 중인 작업이 없어요.');
      return;
    }

    const command = deps.isActive() ? await deps.claim(deviceId) : null;
    // 기다리는 동안 화면이 닫혔거나 사용자가 멈췄으면 실행하지 않음. 취소하지 않은 작업이면 서버가 같은 명령을 다시 줌
    if (!command || !deps.isActive() || deps.isCommandStopped(command)) {
      deps.onStatus('다음 할 일을 기다리는 중이에요.');
      return;
    }
    deps.onStatus(STATUS[command.type]);
    unsent = { commandId: command.commandId, result: await deps.execute(command) };
    await sendUnsent(deviceId);
  };
}

const STATUS: Record<Command['type'], string> = {
  OPEN: '페이지를 여는 중이에요.',
  READ: '화면을 읽는 중이에요.',
  SCROLL: '화면을 넘기는 중이에요.',
  CLICK: '버튼을 누르는 중이에요.',
  INPUT: '승인한 내용을 입력하는 중이에요.',
};

// 다시 보내도 결과가 같은 거절인지. 401은 다시 로그인하면, 408과 429는 잠시 뒤에 성공할 수 있음
function isRejected(error: unknown): boolean {
  if (typeof error !== 'object' || error === null || !('status' in error)) {
    return false;
  }
  const { status } = error;
  return (
    typeof status === 'number' &&
    status >= 400 &&
    status < 500 &&
    ![401, 408, 429].includes(status)
  );
}
