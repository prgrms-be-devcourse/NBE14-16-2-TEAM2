import assert from 'node:assert/strict';
import { test } from 'node:test';
import { loadTs } from '../../scripts/load-ts.mjs';

const { findHeldTasks, isBrowserFirst, mayHaveCommand, toPermission, toWork } = await loadTs(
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

test('반영됐는지 모른 채 멈춘 작업이 남아 있어도 다음 작업의 화면을 보여 줌', () => {
  for (const status of ['PLANNING', 'EXECUTING']) {
    const stuck = { ...TASK, status, reconciliationRequired: true };
    const running = { ...TASK, taskId: 2, planVersion: null, status: 'PLANNING' };
    const asking = { ...running, planVersion: 1, status: 'AWAITING_APPROVAL' };

    // 멈춘 작업에서 대화 보기를 눌렀어도 다음 작업이 페이지를 열면 브라우저를 보여 줌
    const opening = toWork([stuck, running]);
    assert.equal(opening.key, toWork([running]).key, status);
    assert.equal(isBrowserFirst(opening, { workKey: toWork([stuck]).key, isBrowser: false }), true, status);

    // 다음 작업에서 브라우저 보기를 눌렀어도 승인 카드가 오면 대화를 보여 줌
    const waiting = toWork([stuck, asking]);
    assert.equal(isBrowserFirst(waiting, null), false, status);
    assert.equal(isBrowserFirst(waiting, { workKey: opening.key, isBrowser: true }), false, status);
    assert.equal(isBrowserFirst(waiting, { workKey: toWork([stuck]).key, isBrowser: true }), false, status);
  }
});

test('진행 중인 작업이 여럿이면 지금 페이지를 연 작업을 보여 줌', () => {
  const next = { ...TASK, taskId: 2 };
  assert.equal(toWork([TASK, next], 2).taskId, 2);
  assert.equal(toWork([TASK, next], null).taskId, 1);
  // 페이지를 연 작업이 사용자를 기다리면 진행 중인 작업이 먼저
  assert.equal(toWork([TASK, { ...next, status: 'AWAITING_APPROVAL' }], 2).taskId, 1);
});

test('비서가 일하는 동안에만 멈출 수 있음', () => {
  for (const status of ['PLANNING', 'APPROVED', 'EXECUTING']) {
    assert.equal(toWork([{ ...TASK, status }]).canStop, true, status);
  }
  for (const status of ['AWAITING_INPUT', 'CANCELED']) {
    const work = toWork([{ ...TASK, status, reconciliationRequired: true }]);
    assert.equal(work.canStop, false, status);
  }
});

test('이미 보낸 쓰기를 확인하는 작업은 확인 중으로 표시', () => {
  const isChecking = (status, reconciliationRequired) =>
    toWork([{ ...TASK, status, reconciliationRequired }]).isChecking;
  assert.equal(isChecking('EXECUTING', true), true);
  assert.equal(isChecking('CANCELED', true), true);
  assert.equal(isChecking('EXECUTING', false), false);
  assert.equal(isChecking('AWAITING_INPUT', true), false);
});

test('앱이 응답하지 않아 멈춘 작업은 모두 따로 보여 주고, 지금 하는 일로는 고르지 않음', () => {
  const stalled = [1, 2].map((taskId) => ({ ...TASK, taskId, status: 'AWAITING_APP', reconciliationRequired: true }));
  assert.equal(toWork(stalled), null); // 같은 작업의 안내가 두 번 나오지 않음
  assert.deepEqual(findHeldTasks(stalled, null, () => false), stalled);
});

test('사용자가 멈춘 작업은 진행 중인 다른 작업을 가리지 않고 따로 보여 줌', () => {
  const next = { ...TASK, taskId: 2 };
  const isStopped = (taskId) => taskId === 1;
  const work = toWork([TASK, next], 1, isStopped);
  assert.equal(work.taskId, 2);
  assert.deepEqual(findHeldTasks([TASK, next], work, isStopped), [TASK]);

  // 다른 일이 없으면 지금 하는 일로 한 번만 보여 줌
  const only = toWork([TASK], 1, isStopped);
  assert.equal(only.taskId, 1);
  assert.deepEqual(findHeldTasks([TASK], only, isStopped), []);
});
