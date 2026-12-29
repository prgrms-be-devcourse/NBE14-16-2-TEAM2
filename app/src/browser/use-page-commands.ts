import { useCallback, useEffect, useRef, useState } from 'react';
import type { WebView, WebViewMessageEvent } from 'react-native-webview';
import type { ShouldStartLoadRequest, WebViewNavigationEvent } from 'react-native-webview/lib/WebViewTypes';

import { checkBeforeRun, type CommandPermission, type ExecutionResult } from '@/browser/check-command';
import { runOnce, unclearFailure } from '@/browser/command-record';
import { commandRecords } from '@/browser/command-store';
import { NO_PAGES, openNext, type Pages } from '@/browser/open-page';
import {
  buildPageScript,
  type Command,
  type CommandResult,
  type PageCommand,
  type PageMessage,
} from '@/browser/page-script';

const RESULT_TIMEOUT_MS = 10_000;

// 화면이 멈췄다고 보는 기준: 페이지를 여는 중이 아니고, 마지막 변화부터 1초가 지남
// 제출은 새 페이지가 열리기 시작한 것도 확인. 제한 시간은 누른 뒤부터 멈출 때까지 전체에 적용
const SETTLE_MS = 1_000;
const SETTLE_TIMEOUT_MS = 15_000;
const SETTLE_CHECK_MS = 100;

// 명령의 기한은 30초인데 위의 제한을 더하면 35초이므로, 기한에 맞춰 줄임
const SEND_MARGIN_MS = 3_000; // 결과를 서버에 보낼 시간
const READ_MARGIN_MS = 2_000; // 화면이 멈춘 뒤 읽을 시간
const MIN_RUN_MS = 5_000; // 기한이 거의 끝난 명령에도 주는 시간. 결과가 늦더라도 모르는 것보다 나음

type PendingCommand = {
  commandId: number;
  type: PageCommand['type'];
  resolve: (result: CommandResult) => void;
  reject: (error: Error) => void;
  timer: ReturnType<typeof setTimeout>;
};

type LoadState = {
  startCount: number; // 페이지를 열기 시작한 횟수
  requestedCount: number; // 이동을 요청한 페이지가 열리면 startCount가 될 값
  isLoading: boolean;
  hasFailed: boolean;
  changedAt: number;
  url: string;
};

// 서버의 명령대로 페이지를 열고 조작함. 명령은 한 번에 하나만 실행
export function usePageCommands() {
  const webViewRef = useRef<WebView<object>>(null);
  const pendingRef = useRef<PendingCommand | null>(null);
  const isRunningRef = useRef(false); // 누르고 다시 읽는 동안에도 다음 명령을 막음
  const loadRef = useRef<LoadState>({
    startCount: 0,
    requestedCount: 0,
    isLoading: false,
    hasFailed: false,
    changedAt: 0,
    url: '',
  });
  // 열린 페이지. OPEN을 받기 전에는 null. 저절로 열면 제출한 뒤의 확인용 READ가 빈 신청서를 읽을 수 있음
  const [pages, setPages] = useState<Pages>(NO_PAGES);
  const openTaskIdRef = useRef<number | null>(null); // 지금 페이지를 연 작업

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
    (command: PageCommand, deadline: number) =>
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
          Math.min(RESULT_TIMEOUT_MS, deadline - Date.now()),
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

  // 링크를 누르면 서버가 응답하기 전에 불림. 느린 서버를 기다리는 동안 이전 화면을 읽지 않게 함
  const handleNavigationRequest = useCallback((request: ShouldStartLoadRequest) => {
    if (!isSameDocument(request.url, loadRef.current.url)) {
      loadRef.current = { ...loadRef.current, requestedCount: loadRef.current.startCount + 1 };
    }
    return true;
  }, []);

  const handleLoadStart = useCallback(
    (event: WebViewNavigationEvent) => {
      const { loading, url } = event.nativeEvent;
      loadRef.current = {
        ...loadRef.current,
        startCount: loadRef.current.startCount + 1,
        isLoading: loading, // pushState로 주소만 바뀌면 false이고, 끝났다는 이벤트가 오지 않음
        hasFailed: false,
        changedAt: Date.now(),
        url,
      };
      // 답이 오기 전에 페이지가 넘어가면 스크립트가 사라져 답을 받을 수 없음. 눌린 것으로 보고 이어서 읽음
      if (pendingRef.current?.type === 'CLICK') {
        takePending()?.resolve({ status: 'DONE', errorCode: null, screen: null });
      }
    },
    [takePending],
  );

  const handleLoadEnd = useCallback(() => {
    loadRef.current = { ...loadRef.current, isLoading: false, changedAt: Date.now() };
  }, []);

  const handleLoadError = useCallback(() => {
    loadRef.current = { ...loadRef.current, isLoading: false, hasFailed: true, changedAt: Date.now() };
  }, []);

  // 화면이 멈출 때까지 기다림. 제한 시간을 넘기거나 페이지를 열지 못하면 false
  // minStartCount: 페이지를 열기 시작한 횟수가 이 값이 될 때까지는 멈춘 것으로 보지 않음
  const waitUntilSettled = useCallback(async (minStartCount: number, deadline: number) => {
    const limit = Math.min(Date.now() + SETTLE_TIMEOUT_MS, deadline - READ_MARGIN_MS);
    while (Date.now() < limit) {
      const { startCount, requestedCount, isLoading, hasFailed, changedAt } = loadRef.current;
      if (hasFailed) {
        return false;
      }
      const hasOpened = startCount >= Math.max(minStartCount, requestedCount);
      if (hasOpened && !isLoading && Date.now() - changedAt >= SETTLE_MS) {
        return true;
      }
      await new Promise((resolve) => setTimeout(resolve, SETTLE_CHECK_MS));
    }
    // 파일 내려받기처럼 페이지가 열리지 않는 이동이면 다음 명령까지 기다리게 하지 않음
    loadRef.current = { ...loadRef.current, requestedCount: loadRef.current.startCount };
    return false;
  }, []);

  // 페이지를 열거나 누른 뒤의 화면. 같은 commandId로 읽음 (공통 계약 02의 Q2)
  const readAfter = useCallback(
    (command: Command, deadline: number) =>
      runCommand(
        {
          ...command,
          type: 'READ',
          isWrite: false,
          planVersion: null,
          url: null,
          screenCommandId: null,
          elementNo: null,
          expectedValues: null,
          expectedTarget: null,
        },
        deadline,
      ),
    [runCommand],
  );

  // 새 WebView로 열어 앞 페이지의 이벤트와 섞이지 않게 함. 페이지가 열리면 startCount가 될 값을 돌려줌
  const showPage = useCallback((taskId: number, url: string): number => {
    const { startCount, url: currentUrl } = loadRef.current;
    loadRef.current = {
      startCount,
      requestedCount: startCount + 1,
      isLoading: true,
      hasFailed: false,
      changedAt: Date.now(),
      url,
    };
    openTaskIdRef.current = taskId;
    setPages((previous) => openNext(previous, taskId, url, currentUrl));
    return startCount + 1;
  }, []);

  // 다른 작업이 바꾼 페이지를 사용자가 다시 여는 것. 명령을 실행하는 중이면 그 페이지가 사라지므로 열지 않고 false
  const reopenPage = useCallback(
    (taskId: number, url: string): boolean => {
      if (isRunningRef.current) {
        return false;
      }
      showPage(taskId, url);
      return true;
    },
    [showPage],
  );

  const openAndRead = useCallback(
    async (command: Command, url: string, deadline: number): Promise<ExecutionResult> => {
      const minStartCount = showPage(command.taskId, url);
      if (!(await waitUntilSettled(minStartCount, deadline))) {
        return unclearFailure(command);
      }
      return requireScreen(command, await readAfter(command, deadline));
    },
    [readAfter, showPage, waitUntilSettled],
  );

  // 한 번 누르고, 화면이 멈추면 다시 읽음
  // DONE은 눌렀다는 뜻일 뿐임. 신청이 됐는지는 돌려받은 screen의 글로 확인
  const clickAndRead = useCallback(
    async (command: PageCommand, deadline: number): Promise<ExecutionResult> => {
      // 제출은 새 페이지가 열려야 끝남. Android의 onLoadStart는 누른 순간이 아니라 서버가 응답한 뒤에 오므로,
      // 서버가 느리면 조용한 동안 제출 전 화면을 결과로 읽을 수 있음
      const isSubmission = command.expectedTarget !== null;
      const { startCount } = loadRef.current;
      loadRef.current = { ...loadRef.current, requestedCount: startCount };

      const clicked = await runCommand(command, deadline);
      if (clicked.status === 'FAILED') {
        return clicked;
      }
      loadRef.current = { ...loadRef.current, changedAt: Date.now() };
      if (!(await waitUntilSettled(startCount + (isSubmission ? 1 : 0), deadline))) {
        return unclearFailure(command);
      }
      const read = await readAfter(command, deadline);
      // 쓰기는 이미 눌렀으므로, 읽지 못한 이유와 관계없이 반영됐는지 모름
      if (read.status === 'FAILED' && command.isWrite) {
        return unclearFailure(command);
      }
      return requireScreen(command, read);
    },
    [readAfter, runCommand, waitUntilSettled],
  );

  // 명령 하나를 확인하고 실행해 서버에 보낼 결과를 만듦
  // 승인 상태를 조회하지 못하면 Error 발생. 실행하지 않았으므로 같은 명령을 다시 받아 시도하면 됨
  const executeCommand = useCallback(
    async (
      command: Command,
      getPermission: () => Promise<CommandPermission>,
    ): Promise<ExecutionResult> => {
      // 앞의 명령이 끝나기 전에 부르는 것은 앱의 실수이므로 결과가 아니라 Error로 알림
      if (isRunningRef.current) {
        throw new Error('앞의 명령이 아직 끝나지 않았어요.');
      }
      const deadline = Math.max(
        Date.parse(command.expiresAt) - SEND_MARGIN_MS,
        Date.now() + MIN_RUN_MS,
      );
      // 다른 작업이 연 페이지를 읽으면 그 내용을 이 작업의 결과로 답하게 되므로, 페이지가 없는 것으로 봄
      const hasPage = () =>
        webViewRef.current !== null && openTaskIdRef.current === command.taskId;
      const check = () =>
        checkBeforeRun(command, {
          waitForPage: async () => hasPage() && (await waitUntilSettled(0, deadline)),
          getPermission,
          hasPage,
          deadline,
          now: Date.now,
        });
      const run = async () => {
        try {
          if (!isPageCommand(command)) {
            return command.url === null
              ? unclearFailure(command)
              : await openAndRead(command, command.url, deadline);
          }
          return command.type === 'CLICK'
            ? await clickAndRead(command, deadline)
            : requireScreen(command, await runCommand(command, deadline));
        } catch {
          // 스크립트가 답하지 않았거나 화면이 닫힘
          return unclearFailure(command);
        }
      };

      isRunningRef.current = true;
      try {
        return await runOnce(command, commandRecords, check, run);
      } finally {
        isRunningRef.current = false;
      }
    },
    [clickAndRead, openAndRead, runCommand, waitUntilSettled],
  );

  const closePage = useCallback(() => {
    openTaskIdRef.current = null;
    setPages(NO_PAGES);
  }, []);

  return {
    pages,
    closePage,
    reopenPage,
    webViewRef,
    handleMessage,
    handleNavigationRequest,
    handleLoadStart,
    handleLoadEnd,
    handleLoadError,
    executeCommand,
  };
}

function isPageCommand(command: Command): command is PageCommand {
  return command.type !== 'OPEN';
}

// 같은 페이지 안의 위치(#)만 바뀌는지. 이때는 새 페이지가 열리지 않음
function isSameDocument(url: string, currentUrl: string): boolean {
  return url.includes('#') && url.split('#')[0] === currentUrl.split('#')[0];
}

// 서버에 보내는 DONE에는 screen이 필수. 없으면 화면을 읽지 못한 것으로 처리
function requireScreen(command: Command, result: CommandResult): ExecutionResult {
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
