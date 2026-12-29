import assert from 'node:assert/strict';
import { test } from 'node:test';
import { loadTs } from '../../scripts/load-ts.mjs';

const { isBrowserFirst, mayHaveCommand, toPermission, toWork } = await loadTs(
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
    toWork([{ ...TASK, status }]).key,
  );
  assert.notEqual(planning, approved);
  assert.equal(approved, executing);
  assert.notEqual(toWork([{ ...TASK, taskId: 2 }]).key, executing);
});

test('승인을 기다리는 작업만 있으면 하는 일이 없음', () => {
  assert.equal(toWork([{ ...TASK, status: 'AWAITING_APPROVAL' }]), null);
  assert.equal(toWork([]), null);
});

test('반영됐는지 확인하는 중이어도 답이나 승인을 기다리면 대화를 먼저 보여 줌', () => {
  for (const status of ['AWAITING_INPUT', 'AWAITING_APPROVAL']) {
    const work = toWork([{ ...TASK, status, reconciliationRequired: true }]);
    assert.equal(isBrowserFirst(work, null), false, status);
    // 브라우저 보기를 누르면 볼 수 있음
    assert.equal(isBrowserFirst(work, { workKey: work.key, isBrowser: true }), true, status);
  }
  for (const status of ['EXECUTING', 'CANCELED']) {
    const work = toWork([{ ...TASK, status, reconciliationRequired: true }]);
    assert.equal(isBrowserFirst(work, null), true, status);
  }
});

test('실행하는 동안 브라우저를 골랐어도 답을 기다리게 되면 대화를 보여 줌', () => {
  const executing = toWork([TASK]);
  const asking = toWork([{ ...TASK, status: 'AWAITING_INPUT', reconciliationRequired: true }]);
  assert.equal(isBrowserFirst(asking, { workKey: executing.key, isBrowser: true }), false);
});

test('답을 기다리는 작업이 남아 있어도 진행 중인 작업에서는 브라우저를 보여 줌', () => {
  const asking = { ...TASK, status: 'AWAITING_INPUT', reconciliationRequired: true };
  const next = { ...TASK, taskId: 2, planVersion: null, status: 'PLANNING' };
  const closed = { workKey: toWork([asking]).key, isBrowser: false };
  for (const tasks of [[asking, next], [next, asking]]) {
    const work = toWork(tasks);
    assert.equal(work.key, toWork([next]).key);
    assert.equal(isBrowserFirst(work, closed), true);
  }
});
