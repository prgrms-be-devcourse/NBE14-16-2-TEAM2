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
