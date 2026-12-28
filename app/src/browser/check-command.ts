import type { Command, PageErrorCode, Screen } from '@/browser/page-script';

// 앱이 서버에 답할 수 있는 실패 코드. 스크립트의 코드에 앱이 판단하는 코드를 더함
export type CommandErrorCode =
  | PageErrorCode
  | 'NOT_APPROVED'
  | 'COMMAND_EXPIRED'
  | 'PAGE_LOAD_FAILED';

// 서버에 보낼 결과. 스크립트의 결과와 달리 DONE이면 screen이 항상 있음
export type ExecutionResult =
  | { status: 'DONE'; errorCode: null; screen: Screen }
  | { status: 'FAILED'; errorCode: CommandErrorCode; screen: Screen | null };

export type CommandPermission = {
  taskId: number | null; // approvedPlanVersion을 승인한 작업. 버전은 작업마다 1부터 시작하므로 함께 비교
  approvedPlanVersion: number | null; // 사용자가 마지막으로 승인한 제안. 없으면 null
  allowedOrigins: string[]; // 사용자가 허용한 사이트
};

// 쓰기를 시작하는 데 필요한 시간. 누르고, 화면이 멈추기를 기다리고, 다시 읽을 시간
const MIN_WRITE_MS = 4_000;

type RunConditions = {
  waitForPage: () => Promise<boolean>; // 페이지가 다 열렸는지
  getPermission: () => Promise<CommandPermission>;
  hasPage: () => boolean; // 브라우저 화면이 아직 열려 있는지
  deadline: number; // 실행을 끝내야 하는 시각
  now: () => number;
};

// 실행 직전의 확인. 문제가 있으면 실패 코드, 없으면 null
// 승인을 조회하는 동안 화면이 닫히거나 시간이 지날 수 있으므로, 화면과 남은 시간은 조회한 뒤에 확인
// 아직 시작하지 않았으므로 쓰기여도 RESULT_UNKNOWN이 아니라 PAGE_LOAD_FAILED
export async function checkBeforeRun(
  command: Command,
  { waitForPage, getPermission, hasPage, deadline, now }: RunConditions,
): Promise<CommandErrorCode | null> {
  const needsPage = command.type !== 'OPEN';
  const isPageReady = !needsPage || (await waitForPage());
  const errorCode = checkCommand(command, await getPermission(), now());
  if (errorCode) {
    return errorCode;
  }
  if (!isPageReady || (needsPage && !hasPage())) {
    return 'PAGE_LOAD_FAILED';
  }
  return command.isWrite && deadline - now() < MIN_WRITE_MS ? 'PAGE_LOAD_FAILED' : null;
}

// 명령을 실행해도 되는지 확인. 문제가 있으면 실패 코드, 없으면 null
export function checkCommand(
  command: Command,
  permission: CommandPermission,
  now: number,
): CommandErrorCode | null {
  // 쓰기인데 읽기로 표시된 명령은 거절. 그대로 두면 승인 확인을 건너뛰고, 결과를 모를 때도 읽기 실패로 답하게 됨
  if (!command.isWrite && mustBeWrite(command)) {
    return 'NOT_APPROVED';
  }
  // 쓰기는 마지막으로 승인한 제안의 명령만 실행
  if (command.isWrite && !isApproved(command, permission)) {
    return 'NOT_APPROVED';
  }
  // 기한을 숫자(밀리초)로 바꿈. 읽을 수 없는 날짜면 지난 것으로 처리
  const expiresAt = Date.parse(command.expiresAt);
  if (Number.isNaN(expiresAt) || isExpired(expiresAt, now)) {
    return 'COMMAND_EXPIRED';
  }
  if (!isAllowedSite(command.siteOrigin, permission.allowedOrigins)) {
    return 'SITE_NOT_ALLOWED';
  }
  // 여는 주소도 허용한 사이트 안이어야 함
  if (command.type === 'OPEN' && !isSameSite(command.url, command.siteOrigin)) {
    return 'SITE_NOT_ALLOWED';
  }
  return null;
}

// 입력과 제출은 항상 쓰기 (공통 계약 02). expectedTarget과 expectedValues는 제출하는 CLICK에만 있음
function mustBeWrite(command: Command): boolean {
  return (
    command.type === 'INPUT' || command.expectedTarget !== null || command.expectedValues !== null
  );
}

// 같은 작업에서 승인한 바로 그 제안인지
function isApproved(command: Command, permission: CommandPermission): boolean {

  const isSameTask =
    command.taskId === permission.taskId;

  const isSamePlan =
    command.planVersion !== null && command.planVersion === permission.approvedPlanVersion;
  return isSameTask && isSamePlan;
}

// 기한과 지금이 같으면 지난 것으로 봄
function isExpired(expiresAt: number, now: number): boolean {
  return now >= expiresAt;
}

// 목록에 주소(프로토콜·호스트·포트)가 똑같이 있을 때만 허용
function isAllowedSite(siteOrigin: string, allowedOrigins: string[]): boolean {
  return allowedOrigins.includes(siteOrigin);
}

function isSameSite(url: string | null, siteOrigin: string): boolean {
  try {
    return url !== null && new URL(url).origin === siteOrigin;
  } catch {
    return false;
  }
}
