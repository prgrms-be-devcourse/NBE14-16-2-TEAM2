import assert from 'node:assert/strict';
import { test } from 'node:test';
import { loadTs } from '../../scripts/load-ts.mjs';

const { runOnce } = await loadTs(new URL('./command-record.ts', import.meta.url));

const WRITE = { commandId: 10, taskId: 1, planVersion: 2, type: 'CLICK', isWrite: true };
const READ = { ...WRITE, planVersion: null, type: 'READ', isWrite: false };
const DONE = { status: 'DONE', errorCode: null, screen: { text: '신청 완료' } };
const UNKNOWN = { status: 'FAILED', errorCode: 'RESULT_UNKNOWN', screen: null };

function fail() {
  throw new Error('폰의 저장소 오류');
}

// 폰의 저장소 대신 쓰는 기록. log에는 부른 순서가 남음
function createRecords(overrides = {}) {
  const started = new Set();
  const results = new Map();
  const log = [];
  return {
    started,
    results,
    log,
    findResult: (id) => results.get(id) ?? null,
    hasStarted: (id) => started.has(id),
    saveStarted: ({ commandId }) => {
      log.push('STARTED');
      started.add(commandId);
    },
    saveResult: (id, result) => {
      log.push('RESULT');
      results.set(id, result);
    },
    ...overrides,
  };
}

function execute(command, records, { errorCode = null, result = DONE } = {}) {
  return runOnce(
    command,
    records,
    async () => errorCode,
    async () => {
      records.log.push('RUN');
      return result;
    },
  );
}

test('쓰기는 STARTED를 저장한 뒤 실행하고 결과를 저장', async () => {
  const records = createRecords();
  assert.deepEqual(await execute(WRITE, records), DONE);
  assert.deepEqual(records.log, ['STARTED', 'RUN', 'RESULT']);
});

test('같은 쓰기를 다시 받으면 실행하지 않고 저장한 결과로 답함', async () => {
  const records = createRecords();
  await execute(WRITE, records);
  assert.deepEqual(await execute(WRITE, records, { result: UNKNOWN }), DONE);
  assert.equal(records.log.filter((entry) => entry === 'RUN').length, 1);
});

test('STARTED만 남은 쓰기는 실행하지 않고 RESULT_UNKNOWN', async () => {
  const records = createRecords();
  records.started.add(WRITE.commandId);
  assert.deepEqual(await execute(WRITE, records), UNKNOWN);
  assert.deepEqual(records.log, []);
});

test('STARTED가 있으면 기한이 지났어도 COMMAND_EXPIRED가 아니라 RESULT_UNKNOWN', async () => {
  const records = createRecords();
  records.started.add(WRITE.commandId);
  assert.deepEqual(await execute(WRITE, records, { errorCode: 'COMMAND_EXPIRED' }), UNKNOWN);
});

test('시작 기록을 읽을 수 없는 쓰기는 실행하지 않고 RESULT_UNKNOWN', async () => {
  const records = createRecords({ hasStarted: fail });
  assert.deepEqual(await execute(WRITE, records), UNKNOWN);
  assert.deepEqual(records.log, []);
});

test('STARTED를 저장하지 못하면 실행하지 않음', async () => {
  const records = createRecords({ saveStarted: fail });
  const result = await execute(WRITE, records);
  assert.equal(result.errorCode, 'PAGE_LOAD_FAILED');
  assert.deepEqual(records.log, []);
});

test('확인을 통과하지 못한 쓰기는 기록을 남기지 않음', async () => {
  const records = createRecords();
  const result = await execute(WRITE, records, { errorCode: 'NOT_APPROVED' });
  assert.equal(result.errorCode, 'NOT_APPROVED');
  assert.deepEqual(records.log, []);
});

test('결과를 저장하지 못해도 이번 결과는 돌려주고, 다시 받으면 실행하지 않음', async () => {
  const records = createRecords({ saveResult: fail });
  assert.deepEqual(await execute(WRITE, records), DONE);
  assert.deepEqual(await execute(WRITE, records), UNKNOWN);
  assert.equal(records.log.filter((entry) => entry === 'RUN').length, 1);
});

test('저장한 결과를 읽지 못하면 시작 기록으로 판단', async () => {
  const records = createRecords({ findResult: fail });
  assert.deepEqual(await execute(WRITE, records), DONE);
  assert.deepEqual(await execute(WRITE, records), UNKNOWN);
});

test('읽기는 STARTED를 남기지 않고, 시작 기록을 읽지 못해도 실행', async () => {
  const records = createRecords({ hasStarted: fail });
  assert.deepEqual(await execute(READ, records), DONE);
  assert.deepEqual(records.log, ['RUN', 'RESULT']);
});
