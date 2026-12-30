import type { ActiveTask, Conversation } from '@/api/messages';

export const POLL_MS = 2_000;

type ChatPollerDeps = {
  load: () => Promise<Conversation>;
  isActive: () => boolean; // 앱이 앞에 있는지
  onLoaded: (conversation: Conversation) => void;
  onFailed: (cause: unknown) => void;
};

// 다시 조회해야 하는 작업인지. 사용자의 답이나 승인을 기다리는 동안에는 바뀌는 것이 없어 멈춤 (노션 API 기본 명세서)
export function needsPolling({ status, reconciliationRequired }: ActiveTask): boolean {
  return (
    status === 'RECEIVED' ||
    status === 'PLANNING' ||
    status === 'APPROVED' ||
    status === 'EXECUTING' ||
    (reconciliationRequired && status !== 'AWAITING_APP')
  );
}

// 대화 조회의 반복. 진행 중인 작업이 있거나 조회에 실패하면 2초 뒤에 다시 조회
// 실패했을 때는 작업이 있는지 알 수 없음. 여기서 멈추면 승인한 작업의 명령을 받지 못하므로 성공할 때까지 이어 감
export function createChatPoller({ load, isActive, onLoaded, onFailed }: ChatPollerDeps) {
  let isOpen = false;
  let lastRun = 0; // 마지막에 시작한 조회. 그 전에 시작한 조회의 답은 버림
  let timer: ReturnType<typeof setTimeout> | undefined;
  let waiting: (() => void)[] = []; // 다음 조회가 성공하면 부를 함수

  async function run() {
    const current = ++lastRun;
    clearTimeout(timer);
    if (!isOpen || !isActive()) {
      return;
    }
    let isAgain = true;
    try {
      const conversation = await load();
      if (current !== lastRun) {
        return;
      }
      isAgain = conversation.activeTasks.some(needsPolling);
      onLoaded(conversation);
      const callbacks = waiting;
      waiting = [];
      callbacks.forEach((callback) => callback());
    } catch (cause) {
      if (current !== lastRun) {
        return;
      }
      onFailed(cause);
    }
    // 조회가 끝난 뒤에 다음 조회를 예약. 서버가 느려도 요청이 쌓이지 않음
    timer = isAgain ? setTimeout(run, POLL_MS) : undefined;
  }

  return {
    // 화면이 보이기 시작할 때
    start() {
      isOpen = true;
      return run();
    },
    // 화면이 가려질 때
    stop() {
      isOpen = false;
      lastRun += 1;
      clearTimeout(timer);
    },
    // 지금 다시 조회. onFresh는 이 뒤에 시작한 조회가 처음 성공했을 때 한 번 부름
    refresh(onFresh?: () => void) {
      if (onFresh) {
        waiting.push(onFresh);
      }
      return run();
    },
  };
}
