import assert from 'node:assert/strict';
import { test } from 'node:test';
import { loadTs } from '../../scripts/load-ts.mjs';

const { createTaskResumer } = await loadTs(new URL('./task-resumer.ts', import.meta.url));

const STALLED = [{ taskId: 1, status: 'AWAITING_APP' }];
const NONE = () => false;

// errors: 앞에서부터 하나씩 실패함. fresh: 최신 대화를 받으면 부를 함수
function setUp({ errors = [], deviceId = 7 } = {}) {
  const log = [];
  const view = { states: new Map(), fresh: [], deviceId };
  const resumer = createTaskResumer({
    getDeviceId: () => view.deviceId,
    resume: async (device, taskId) => {
      log.push(`resume ${device} ${taskId}`);
      if (errors.length > 0) {
        throw errors.shift();
      }
    },
    refresh: (onFresh) => {
      log.push('refresh');
      if (onFresh) {
        view.fresh.push(onFresh);
      }
    },
    toMessage: (cause) => cause.message,
    onChange: (states) => {
      view.states = states;
    },
  });
  resumer.open();
  return { resumer, log, view };
}

test('앱을 열면 멈춘 작업만 이어서 함', async () => {
  const { resumer, log } = setUp();
  const others = ['PLANNING', 'AWAITING_INPUT', 'AWAITING_APPROVAL', 'EXECUTING', 'CANCELED'];
  await resumer.requestStalled(
    [...others.map((status, index) => ({ taskId: index + 10, status })), ...STALLED],
    NONE,
  );
  assert.deepEqual(log, ['resume 7 1', 'refresh']);
});

test('열려 있는 동안 또 멈추면 저절로 되풀이하지 않고, 누르거나 앱을 다시 열면 이어서 함', async () => {
  const { resumer, log, view } = setUp();
  const count = () => log.filter((entry) => entry.startsWith('resume')).length;
  await resumer.requestStalled(STALLED, NONE);
  view.fresh.shift()();
  await resumer.requestStalled(STALLED, NONE);
  assert.equal(count(), 1);

  await resumer.request(1);
  assert.equal(count(), 2);
  view.fresh.shift()();

  resumer.open();
  await resumer.requestStalled(STALLED, NONE);
  assert.equal(count(), 3);
});

test('최신 대화를 받을 때까지 다시 요청하지 않음', async () => {
  const { resumer, log, view } = setUp();
  await resumer.request(1);
  await resumer.request(1);
  assert.deepEqual(log, ['resume 7 1', 'refresh']);
  assert.deepEqual(view.states.get(1), { error: null });
  view.fresh.shift()();
  assert.equal(view.states.size, 0);
});

test('실패하면 이유를 보여 주고, 다시 누를 수 있음', async () => {
  const { resumer, log, view } = setUp({ errors: [new Error('다른 폰에서 시작한 작업이에요.')] });
  await resumer.requestStalled(STALLED, NONE);
  assert.deepEqual(view.states.get(1), { error: '다른 폰에서 시작한 작업이에요.' });
  await resumer.requestStalled(STALLED, NONE); // 실패한 것도 저절로 되풀이하지 않음
  assert.deepEqual(log, ['resume 7 1', 'refresh']);
  await resumer.request(1);
  assert.equal(log.filter((entry) => entry === 'resume 7 1').length, 2);
});

test('다시 진행된 작업의 실패 이유는 지움', async () => {
  const { resumer, view } = setUp({ errors: [new Error('연결 실패')] });
  await resumer.requestStalled(STALLED, NONE);
  await resumer.requestStalled([{ taskId: 1, status: 'PLANNING' }], NONE);
  assert.equal(view.states.size, 0);
});

test('사용자가 멈춘 작업은 저절로 이어서 하지 않음', async () => {
  const { resumer, log } = setUp();
  await resumer.requestStalled(STALLED, (taskId) => taskId === 1);
  assert.deepEqual(log, []);
});

test('폰을 등록하기 전에는 요청하지 않고, 등록한 뒤에 다시 시도', async () => {
  const { resumer, log, view } = setUp({ deviceId: null });
  await resumer.requestStalled(STALLED, NONE);
  assert.deepEqual(log, []);
  assert.notEqual(view.states.get(1).error, null);
  view.deviceId = 7;
  await resumer.requestStalled(STALLED, NONE);
  assert.deepEqual(log, ['resume 7 1', 'refresh']);
});
