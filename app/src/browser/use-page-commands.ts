import { useCallback, useEffect, useRef } from 'react';
import type { WebView, WebViewMessageEvent } from 'react-native-webview';

import { checkCommand, type CommandPermission, type ExecutionResult } from '@/browser/check-command';
import {
  buildPageScript,
  type CommandResult,
  type PageCommand,
  type PageMessage,
} from '@/browser/page-script';

const RESULT_TIMEOUT_MS = 10_000;

// 누른 뒤 화면이 멈췄다고 보는 기준: 페이지를 여는 중이 아니고, 마지막 변화부터 1초가 지남
// 제출은 새 페이지가 열리기 시작한 것도 확인. 제한 시간은 누른 뒤부터 멈출 때까지 전체에 적용
const SETTLE_MS = 1_000;
const SETTLE_TIMEOUT_MS = 15_000;
const SETTLE_CHECK_MS = 100;

type PendingCommand = {
  commandId: number;
  type: PageCommand['type'];
  resolve: (result: CommandResult) => void;
  reject: (error: Error) => void;
  timer: ReturnType<typeof setTimeout>;
};

// 열려 있는 페이지에 명령을 보내고 결과를 기다림. 명령은 한 번에 하나만 실행
export function usePageCommands() {
  const webViewRef = useRef<WebView<object>>(null);
  const pendingRef = useRef<PendingCommand | null>(null);
  const isRunningRef = useRef(false); // 누르고 다시 읽는 동안에도 다음 명령을 막음
  const loadRef = useRef({ startCount: 0, isLoading: false, hasFailed: false, changedAt: 0 });

  // 기다리는 명령을 꺼내고 자리를 비움. 답이 두 번 와도 한 번만 처리됨
  const takePending = useCallback(() => {
    const pending = pendingRef.current;
    pendingRef.current = null;
    if (pending) {
      clearTimeout(pending.timer);
    }
    return pending;
  }, []);

  // 화면을 나가면 기다리던 명령을 정리
  useEffect(() => {
    return () => takePending()?.reject(new Error('브라우저 화면이 닫혔어요.'));
  }, [takePending]);

  // 결과를 받지 못하면 Error 발생. 쓰기 명령은 이때 이미 반영됐을 수 있으므로 다시 실행하지 않음
  const runCommand = useCallback(
    (command: PageCommand) =>
      new Promise<CommandResult>((resolve, reject) => {
        const webView = webViewRef.current;
        if (!webView) {
          reject(new Error('열린 페이지가 없어요.'));
          return;
        }
        if (pendingRef.current) {
          reject(new Error('앞의 명령이 아직 끝나지 않았어요.'));
          return;
        }

        const timer = setTimeout(
          () => takePending()?.reject(new Error('페이지가 응답하지 않아요. 페이지가 다 열렸는지 확인해 주세요.')),
          RESULT_TIMEOUT_MS,
        );
        pendingRef.current = { commandId: command.commandId, type: command.type, resolve, reject, timer };
        webView.injectJavaScript(buildPageScript(command));
      }),
    [takePending],
  );

  // 메시지는 페이지도 보낼 수 있으므로 기다리는 commandId의 답만 받음
  const handleMessage = useCallback(
    (event: WebViewMessageEvent) => {
      const message = parseMessage(event.nativeEvent.data);
      if (message && message.commandId === pendingRef.current?.commandId) {
        takePending()?.resolve(message.result);
      }
    },
    [takePending],
  );

  const handleLoadStart = useCallback(() => {
    loadRef.current = {
      startCount: loadRef.current.startCount + 1,
      isLoading: true,
      hasFailed: false,
      changedAt: Date.now(),
    };
    // 답이 오기 전에 페이지가 넘어가면 스크립트가 사라져 답을 받을 수 없음. 눌린 것으로 보고 이어서 읽음
    if (pendingRef.current?.type === 'CLICK') {
      takePending()?.resolve({ status: 'DONE', errorCode: null, screen: null });
    }
  }, [takePending]);

  const handleLoadEnd = useCallback(() => {
    loadRef.current = { ...loadRef.current, isLoading: false, changedAt: Date.now() };
  }, []);

  const handleLoadError = useCallback(() => {
    loadRef.current = { ...loadRef.current, isLoading: false, hasFailed: true, changedAt: Date.now() };
  }, []);

  // 화면이 멈출 때까지 기다림. 제한 시간을 넘기거나 페이지를 열지 못하면 false
  // minStartCount: 페이지를 열기 시작한 횟수가 이 값이 될 때까지는 멈춘 것으로 보지 않음
  const waitUntilSettled = useCallback(async (minStartCount: number) => {
    const deadline = Date.now() + SETTLE_TIMEOUT_MS;
    while (Date.now() < deadline) {
      const { startCount, isLoading, hasFailed, changedAt } = loadRef.current;
      if (hasFailed) {
        return false;
      }
      const hasOpened = startCount >= minStartCount;
      if (hasOpened && !isLoading && Date.now() - changedAt >= SETTLE_MS) {
        return true;
      }
      await new Promise((resolve) => setTimeout(resolve, SETTLE_CHECK_MS));
    }
    return false;
  }, []);

  // 한 번 누르고, 화면이 멈추면 같은 commandId로 다시 읽음 (공통 계약 02의 Q2)
  // DONE은 눌렀다는 뜻일 뿐임. 신청이 됐는지는 돌려받은 screen의 글로 확인
  const clickAndRead = useCallback(
    async (command: PageCommand): Promise<ExecutionResult> => {
      // 제출은 새 페이지가 열려야 끝남. Android의 onLoadStart는 누른 순간이 아니라 서버가 응답한 뒤에 오므로,
      // 서버가 느리면 조용한 동안 제출 전 화면을 결과로 읽을 수 있음
      const isSubmission = command.expectedTarget !== null;
      const minStartCount = loadRef.current.startCount + (isSubmission ? 1 : 0);

      const clicked = await runCommand(command);
      if (clicked.status === 'FAILED') {
        return clicked;
      }
      loadRef.current = { ...loadRef.current, changedAt: Date.now() };
      if (!(await waitUntilSettled(minStartCount))) {
        return unclearFailure(command);
      }
      const read = await runCommand({
        ...command,
        type: 'READ',
        isWrite: false,
        planVersion: null,
        screenCommandId: null,
        elementNo: null,
        expectedValues: null,
        expectedTarget: null,
      });
      // 쓰기는 이미 눌렀으므로, 읽지 못한 이유와 관계없이 반영됐는지 모름
      if (read.status === 'FAILED' && command.isWrite) {
        return unclearFailure(command);
      }
      return requireScreen(command, read);
    },
    [runCommand, waitUntilSettled],
  );

  // 명령 하나를 확인하고 실행해 서버에 보낼 결과를 만듦
  const executeCommand = useCallback(
    async (command: PageCommand, permission: CommandPermission): Promise<ExecutionResult> => {
      // 앞의 명령이 끝나기 전에 부르는 것은 앱의 실수이므로 결과가 아니라 Error로 알림
      if (isRunningRef.current) {
        throw new Error('앞의 명령이 아직 끝나지 않았어요.');
      }
      const errorCode = checkCommand(command, permission, Date.now());
      if (errorCode) {
        return { status: 'FAILED', errorCode, screen: null };
      }
      // 시작하기 전의 실패라 쓰기여도 반영되지 않은 것이 확실함
      if (!webViewRef.current || loadRef.current.hasFailed) {
        return { status: 'FAILED', errorCode: 'PAGE_LOAD_FAILED', screen: null };
      }

      isRunningRef.current = true;
      try {
        return command.type === 'CLICK'
          ? await clickAndRead(command)
          : requireScreen(command, await runCommand(command));
      } catch {
        // 스크립트가 답하지 않았거나 화면이 닫힘
        return unclearFailure(command);
      } finally {
        isRunningRef.current = false;
      }
    },
    [clickAndRead, runCommand],
  );

  return {
    webViewRef,
    handleMessage,
    handleLoadStart,
    handleLoadEnd,
    handleLoadError,
    executeCommand,
  };
}

// 실행됐는지 알 수 없는 실패. 읽기는 다시 해도 되지만, 쓰기는 이미 반영됐을 수 있어 다시 실행하지 않음 (안건 Q11)
function unclearFailure(command: PageCommand): ExecutionResult {
  return {
    status: 'FAILED',
    errorCode: command.isWrite ? 'RESULT_UNKNOWN' : 'PAGE_LOAD_FAILED',
    screen: null,
  };
}

// 서버에 보내는 DONE에는 screen이 필수. 없으면 화면을 읽지 못한 것으로 처리
function requireScreen(command: PageCommand, result: CommandResult): ExecutionResult {
  if (result.status === 'FAILED') {
    return result;
  }
  return result.screen ? { ...result, screen: result.screen } : unclearFailure(command);
}

function parseMessage(data: string): PageMessage | null {
  try {
    const message: unknown = JSON.parse(data);
    return isPageMessage(message) ? message : null;
  } catch {
    return null;
  }
}

function isPageMessage(message: unknown): message is PageMessage {
  return (
    typeof message === 'object' &&
    message !== null &&
    'commandId' in message &&
    typeof message.commandId === 'number' &&
    'result' in message &&
    typeof message.result === 'object' &&
    message.result !== null &&
    'status' in message.result
  );
}
