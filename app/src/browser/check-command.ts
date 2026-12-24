import type { PageCommand, PageErrorCode, Screen } from '@/browser/page-script';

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
  approvedPlanVersion: number | null; // 사용자가 마지막으로 승인한 제안. 없으면 null
  allowedOrigins: string[]; // 사용자가 허용한 사이트
};

// 명령을 실행해도 되는지 확인. 문제가 있으면 실패 코드, 없으면 null
export function checkCommand(
  command: PageCommand,
  permission: CommandPermission,
  now: number,
): CommandErrorCode | null {
  // 쓰기인데 읽기로 표시된 명령은 거절. 그대로 두면 승인 확인을 건너뛰고, 결과를 모를 때도 읽기 실패로 답하게 됨
  if (!command.isWrite && mustBeWrite(command)) {
    return 'NOT_APPROVED';
  }
  // 쓰기는 마지막으로 승인한 제안의 명령만 실행
  if (
    command.isWrite &&
    (command.planVersion === null || command.planVersion !== permission.approvedPlanVersion)
  ) {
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
  return null;
}

// 입력과 제출은 항상 쓰기 (공통 계약 02). expectedTarget과 expectedValues는 제출하는 CLICK에만 있음
function mustBeWrite(command: PageCommand): boolean {
  return (
    command.type === 'INPUT' || command.expectedTarget !== null || command.expectedValues !== null
  );
}

// 기한과 지금이 같으면 지난 것으로 봄
function isExpired(expiresAt: number, now: number): boolean {
  return now >= expiresAt;
}

// 목록에 주소(프로토콜·호스트·포트)가 똑같이 있을 때만 허용
function isAllowedSite(siteOrigin: string, allowedOrigins: string[]): boolean {
  return allowedOrigins.includes(siteOrigin);
}
