import assert from 'node:assert/strict';
import { test } from 'node:test';
import { loadTs } from '../../scripts/load-ts.mjs';

const { checkBeforeRun, checkCommand } = await loadTs(new URL('./check-command.ts', import.meta.url));

const NOW = Date.parse('2026-12-28T12:00:00+09:00');
const SITE = 'http://localhost:8090';
const TARGET = { actionUrl: `${SITE}/meetup/apply`, method: 'POST', contextLabel: '모임 신청' };
const PERMISSION = { taskId: 1, approvedPlanVersion: 2, allowedOrigins: [SITE] };

const READ = {
  commandId: 10,
  taskId: 1,
  commandNo: 1,
  type: 'READ',
  isWrite: false,
  planVersion: null,
  siteOrigin: SITE,
  url: null,
  screenCommandId: null,
  elementNo: null,
  label: null,
  value: null,
  direction: null,
  expectedValues: null,
  expectedTarget: null,
  expiresAt: '2026-12-28T12:00:30+09:00',
};
const INPUT = { ...READ, type: 'INPUT', isWrite: true, planVersion: 2, elementNo: 1, label: '이름', value: '김햇지' };
const SUBMIT = { ...READ, type: 'CLICK', isWrite: true, planVersion: 2, expectedValues: [], expectedTarget: TARGET };
const NOT_YET_APPROVED = { ...PERMISSION, taskId: null, approvedPlanVersion: null };

const CASES = [
  ['승인한 입력', INPUT, PERMISSION, null],
  ['승인한 제출', SUBMIT, PERMISSION, null],
  ['승인 전의 읽기', READ, NOT_YET_APPROVED, null],
  ['다른 작업의 읽기', { ...READ, taskId: 2 }, PERMISSION, null],

  ['승인 전의 쓰기', INPUT, NOT_YET_APPROVED, 'NOT_APPROVED'],
  ['버전이 없는 쓰기', { ...INPUT, planVersion: null }, NOT_YET_APPROVED, 'NOT_APPROVED'],
  ['지난 버전의 쓰기', { ...INPUT, planVersion: 1 }, PERMISSION, 'NOT_APPROVED'],
  ['버전이 같은 다른 작업의 쓰기', { ...INPUT, taskId: 2 }, PERMISSION, 'NOT_APPROVED'],
  ['읽기로 표시한 입력', { ...INPUT, isWrite: false }, PERMISSION, 'NOT_APPROVED'],
  ['읽기로 표시한 제출', { ...SUBMIT, isWrite: false }, PERMISSION, 'NOT_APPROVED'],

  ['기한 직전', { ...INPUT, expiresAt: '2026-12-28T12:00:01+09:00' }, PERMISSION, null],
  ['기한과 같은 시각', { ...INPUT, expiresAt: '2026-12-28T12:00:00+09:00' }, PERMISSION, 'COMMAND_EXPIRED'],
  ['읽을 수 없는 기한', { ...READ, expiresAt: '내일' }, PERMISSION, 'COMMAND_EXPIRED'],

  ['허용하지 않은 사이트', { ...READ, siteOrigin: 'https://example.com' }, PERMISSION, 'SITE_NOT_ALLOWED'],
  ['허용한 사이트 열기', { ...READ, type: 'OPEN', url: `${SITE}/meetup/apply` }, PERMISSION, null],
  ['다른 사이트 열기', { ...READ, type: 'OPEN', url: 'https://example.com/' }, PERMISSION, 'SITE_NOT_ALLOWED'],
  ['주소가 없는 열기', { ...READ, type: 'OPEN' }, PERMISSION, 'SITE_NOT_ALLOWED'],
  ['포트가 다른 사이트', { ...READ, siteOrigin: 'http://localhost:8091' }, PERMISSION, 'SITE_NOT_ALLOWED'],
];

for (const [name, command, permission, expected] of CASES) {
  test(`실행 전 확인: ${name}`, () => {
    assert.equal(checkCommand(command, permission, NOW), expected);
  });
}

// 승인을 조회하는 동안 시간이 지나거나 화면이 닫히는 상황을 만듦
function runCheck(command, { lookupMs = 0, closes = false, isPageReady = true, deadline = NOW + 9_000 } = {}) {
  let now = NOW;
  let isOpen = true;
  return checkBeforeRun(command, {
    waitForPage: async () => isPageReady,
    getPermission: async () => {
      now += lookupMs;
      isOpen = !closes;
      return PERMISSION;
    },
    hasPage: () => isOpen,
    deadline,
    now: () => now,
  });
}

test('실행 직전: 화면이 열려 있고 시간이 남았으면 실행', async () => {
  assert.equal(await runCheck(SUBMIT), null);
  assert.equal(await runCheck(READ), null);
});

test('실행 직전: 승인을 조회하느라 시간이 모자라면 쓰기를 시작하지 않음', async () => {
  assert.equal(await runCheck(SUBMIT, { lookupMs: 5_000 }), null); // 4초 남음
  assert.equal(await runCheck(SUBMIT, { lookupMs: 5_001 }), 'PAGE_LOAD_FAILED');
  assert.equal(await runCheck(INPUT, { lookupMs: 10_000 }), 'PAGE_LOAD_FAILED'); // 기한 전이지만 끝낼 시각이 지남
});

test('실행 직전: 승인을 조회하는 동안 화면이 닫히면 시작하지 않음', async () => {
  assert.equal(await runCheck(SUBMIT, { closes: true }), 'PAGE_LOAD_FAILED');
  assert.equal(await runCheck(READ, { closes: true }), 'PAGE_LOAD_FAILED');
});

test('실행 직전: 페이지가 열리지 않았으면 시작하지 않음. 여는 명령은 페이지가 없어도 됨', async () => {
  assert.equal(await runCheck(SUBMIT, { isPageReady: false }), 'PAGE_LOAD_FAILED');
  const open = { ...READ, type: 'OPEN', url: `${SITE}/meetup/apply` };
  assert.equal(await runCheck(open, { isPageReady: false, closes: true }), null);
});

test('실행 직전: 기한이 지났거나 승인하지 않았으면 그 이유로 답함', async () => {
  assert.equal(await runCheck(SUBMIT, { lookupMs: 30_000, closes: true }), 'COMMAND_EXPIRED');
  assert.equal(await runCheck({ ...SUBMIT, planVersion: 1 }, { closes: true }), 'NOT_APPROVED');
});
