import assert from 'node:assert/strict';
import { test } from 'node:test';
import { loadTs } from '../../scripts/load-ts.mjs';

const { mayHaveCommand, toPermission, toWorkKey } = await loadTs(
  new URL('./command-permission.ts', import.meta.url),
);

const TASK = { taskId: 1, status: 'EXECUTING', planVersion: 2, reconciliationRequired: false };
const NONE = { taskId: null, approvedPlanVersion: null, allowedOrigins: [] };

test('승인한 뒤의 상태일 때만 제안의 버전을 승인한 버전으로 봄', () => {
  for (const status of ['APPROVED', 'EXECUTING']) {
    assert.deepEqual(toPermission(1, [{ ...TASK, status }], []), {
      taskId: 1,
      approvedPlanVersion: 2,
      allowedOrigins: [],
    });
  }
  for (const status of ['PLANNING', 'AWAITING_APPROVAL', 'AWAITING_APP', 'CANCELED']) {
    assert.deepEqual(toPermission(1, [{ ...TASK, status }], []), NONE, status);
  }
});

test('목록에 없는 작업과 반영 여부를 확인하는 작업은 승인이 없는 것으로 봄', () => {
  assert.deepEqual(toPermission(2, [TASK], []), NONE);
  assert.deepEqual(toPermission(1, [{ ...TASK, reconciliationRequired: true }], []), NONE);
});

test('진행 중이거나 반영 여부를 확인하는 작업이 있을 때만 명령을 가져옴', () => {
  const statuses = ['RECEIVED', 'PLANNING', 'AWAITING_INPUT', 'AWAITING_APPROVAL', 'APPROVED', 'EXECUTING', 'AWAITING_APP'];
  assert.deepEqual(
    statuses.filter((status) => mayHaveCommand({ ...TASK, status })),
    ['PLANNING', 'APPROVED', 'EXECUTING'],
  );
  assert.equal(mayHaveCommand({ ...TASK, status: 'CANCELED', reconciliationRequired: true }), true);
});

test('제안을 만들 때와 승인한 뒤는 다른 일로, 승인과 실행은 같은 일로 봄', () => {
  const [planning, approved, executing] = ['PLANNING', 'APPROVED', 'EXECUTING'].map((status) =>
    toWorkKey([{ ...TASK, status }]),
  );
  assert.notEqual(planning, approved);
  assert.equal(approved, executing);
  assert.notEqual(toWorkKey([{ ...TASK, taskId: 2 }]), executing);
});

test('승인을 기다리는 작업만 있으면 하는 일이 없음', () => {
  assert.equal(toWorkKey([{ ...TASK, status: 'AWAITING_APPROVAL' }]), null);
  assert.equal(toWorkKey([]), null);
});
