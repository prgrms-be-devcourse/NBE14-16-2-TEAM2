import { PAGE_RUNTIME } from './page-runtime.generated';

// 공통 계약(docs/contracts/02-browser.md)의 명령
export type Command = {
  commandId: number;
  taskId: number;
  commandNo: number;
  type: 'OPEN' | 'READ' | 'CLICK' | 'INPUT' | 'SCROLL';
  isWrite: boolean;
  planVersion: number | null;
  siteOrigin: string;
  url: string | null;
  screenCommandId: number | null;
  elementNo: number | null;
  value: string | null;
  direction: 'UP' | 'DOWN' | null;
  expectedValues: { elementNo: number; label: string; value: string }[] | null;
  expectedTarget: SubmissionTarget | null;
  expiresAt: string;
};

export type SubmissionTarget = { actionUrl: string; method: string; contextLabel: string };

// OPEN은 앱이 주소를 여는 명령이라 스크립트로 보내지 않음
export type PageCommand = Command & { type: Exclude<Command['type'], 'OPEN'> };

export type PageErrorCode =
  | 'ELEMENT_NOT_FOUND'
  | 'SCREEN_CHANGED'
  | 'VALUE_MISMATCH'
  | 'SITE_NOT_ALLOWED'
  | 'RESULT_UNKNOWN';

export type Screen = {
  url: string;
  title: string | null;
  text: string;
  truncated: boolean;
  hasPasswordField: boolean;
  submissionTargets: ({ elementNo: number } & SubmissionTarget)[];
};

// CLICK이 DONE이면 screen이 null. 앱이 같은 commandId로 READ를 실행해 채운 뒤 서버에 보냄
export type CommandResult =
  | { status: 'DONE'; errorCode: null; screen: Screen | null }
  | { status: 'FAILED'; errorCode: PageErrorCode; screen: Screen | null };

// WebView의 onMessage로 오는 event.nativeEvent.data를 JSON으로 읽은 값
export type PageMessage = { commandId: number; result: CommandResult };

// WebView의 injectJavaScript에 넣을 코드. 페이지가 바뀌었는지와 관계없이 매번 그대로 넣으면 됨
export function buildPageScript(command: PageCommand): string {
  return `${PAGE_RUNTIME}
(function (command) {
  window.__hedge.executeCommand(command).then(function (result) {
    window.ReactNativeWebView.postMessage(JSON.stringify({ commandId: command.commandId, result: result }));
  });
})(${JSON.stringify(command)});
true;`;
}
