import type { CommandPermission } from '@/browser/check-command';
import type { PageCommand } from '@/browser/page-script';

let lastCommandId = 0;

// 서버 없이 시험할 때 쓰는 명령. HEDGEV2-29에서 서버의 명령을 받게 되면 삭제
// 필요한 값만 넣으면 나머지는 기본값으로 채움
//   예: createTestCommand(pageUrl, { type: 'SCROLL', direction: 'DOWN' })
export function createTestCommand(
  pageUrl: string,
  command: Pick<PageCommand, 'type'> & Partial<PageCommand>,
): PageCommand {
  lastCommandId += 1;
  const isWrite = command.type === 'INPUT' || command.type === 'CLICK';
  return {
    commandId: lastCommandId,
    taskId: 1,
    commandNo: lastCommandId,
    isWrite,
    planVersion: isWrite ? 1 : null, // 쓰기는 승인받은 제안의 버전이 필요. 시험에서는 1로 고정
    siteOrigin: new URL(pageUrl).origin,
    url: null,
    screenCommandId: null,
    elementNo: null,
    label: null,
    value: null,
    direction: null,
    expectedValues: null,
    expectedTarget: null,
    expiresAt: new Date(Date.now() + 30_000).toISOString(),
    ...command,
  };
}

// 시험용 권한. 제안 1을 승인했고, 연습용 사이트만 허용한 상태
export function createTestPermission(pageUrl: string): CommandPermission {
  return { approvedPlanVersion: 1, allowedOrigins: [new URL(pageUrl).origin] };
}

// 실행 전 확인을 시험할 명령과 예상 결과. 앞의 세 개는 한 가지씩만 어긋남
// 확인을 잘못 통과해도 페이지가 바뀌지 않도록, 입력할 칸을 정하지 않음
export function createCheckCases(pageUrl: string) {
  return [
    {
      name: '승인하지 않은 쓰기',
      command: createTestCommand(pageUrl, { type: 'INPUT', planVersion: 2 }),
      expected: 'NOT_APPROVED',
    },
    {
      name: '기한이 지난 쓰기',
      command: createTestCommand(pageUrl, {
        type: 'INPUT',
        expiresAt: new Date(Date.now() - 1_000).toISOString(),
      }),
      expected: 'COMMAND_EXPIRED',
    },
    {
      name: '허용하지 않은 사이트',
      command: createTestCommand(pageUrl, { type: 'INPUT', siteOrigin: 'https://not-allowed.example' }),
      expected: 'SITE_NOT_ALLOWED',
    },
    {
      name: '문제없는 읽기',
      command: createTestCommand(pageUrl, { type: 'READ' }),
      expected: 'DONE',
    },
  ];
}
