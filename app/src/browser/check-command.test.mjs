import assert from 'node:assert/strict';
import { test } from 'node:test';
import { loadTs } from '../../scripts/load-ts.mjs';

const { checkCommand } = await loadTs(new URL('./check-command.ts', import.meta.url));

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
