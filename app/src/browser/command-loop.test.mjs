import assert from 'node:assert/strict';
import { test } from 'node:test';
import { loadTs } from '../../scripts/load-ts.mjs';

const { createCommandLoop } = await loadTs(new URL('./command-loop.ts', import.meta.url));

const RESULT = { status: 'DONE', errorCode: null, screen: { text: '화면' } };

// 명령을 순서대로 주는 가짜 서버. log에는 부른 순서가 남음
function setUp(overrides = {}) {
  const commands = [10, 11].map((commandId) => ({ commandId, type: 'READ' }));
  const log = [];
  const tick = createCommandLoop({
    getDeviceId: () => 7,
    getActiveTasks: () => [{ status: 'EXECUTING' }],
    mayHaveCommand: () => true,
    isStopped: () => false,
    isCommandStopped: () => false,
    claim: async (deviceId) => {
      log.push(`claim ${deviceId}`);
      return commands.shift() ?? null;
    },
    execute: async ({ commandId }) => {
      log.push(`execute ${commandId}`);
      return RESULT;
    },
    send: async (deviceId, commandId) => {
      log.push(`send ${commandId}`);
    },
    findUnsent: () => null,
    clearSaved: async () => {
      log.push('clear');
    },
    isActive: () => true,
    closePage: () => {
      log.push('close');
    },
    onStatus: () => {},
    ...overrides,
  });
  return { tick, log };
}

// 처음 몇 번만 실패하는 send
function failingSend(log, errors) {
  return async (deviceId, commandId) => {
    log.push(`send ${commandId}`);
    if (errors.length > 0) {
      throw errors.shift();
    }
  };
}

test('명령을 가져와 실행하고 결과를 보낸 뒤 폰에 저장한 결과를 지움', async () => {
  const { tick, log } = setUp();
  await tick();
  assert.deepEqual(log, ['claim 7', 'execute 10', 'send 10', 'clear']);
});

test('결과를 보내지 못하면 다음 명령을 가져오지 않고 같은 결과를 다시 보냄', async () => {
  const sent = [];
  const { tick, log } = setUp({ send: failingSend(sent, [{ status: null }, { status: 503 }]) });
  await assert.rejects(tick());
  await assert.rejects(tick());
  assert.deepEqual(log, ['claim 7', 'execute 10']);
  await tick();
  assert.deepEqual(sent, ['send 10', 'send 10', 'send 10', 'send 11']);
  assert.deepEqual(log, ['claim 7', 'execute 10', 'clear', 'claim 7', 'execute 11', 'clear']);
});

test('서버가 거절한 결과는 다시 보내지 않음', async () => {
  for (const status of [400, 404, 409]) {
    const sent = [];
    const { tick, log } = setUp({ send: failingSend(sent, [{ status }]) });
    await tick();
    await tick();
    assert.deepEqual(sent, ['send 10', 'send 11']);
    assert.equal(log.filter((entry) => entry === 'clear').length, 2);
  }
});

test('로그인이 만료돼 보내지 못한 결과는 남겨 둠', async () => {
  const { tick, log } = setUp({ send: failingSend([], [{ status: 401 }]) });
  await assert.rejects(tick());
  assert.equal(log.includes('clear'), false);
});

test('앱이 꺼지기 전에 보내지 못한 결과를 먼저 보냄', async () => {
  const { tick, log } = setUp({ findUnsent: () => ({ commandId: 9, result: RESULT }) });
  await tick();
  assert.deepEqual(log.slice(0, 3), ['send 9', 'clear', 'claim 7']);
});

test('승인 상태를 조회하지 못해 실행하지 않은 명령은 결과를 보내지 않음', async () => {
  const { tick, log } = setUp({ execute: () => Promise.reject(new Error('연결 실패')) });
  await assert.rejects(tick());
  assert.deepEqual(log, ['claim 7']);
});

test('등록하지 않았거나 진행 중인 작업이 없으면 명령을 가져오지 않음', async () => {
  for (const overrides of [{ getDeviceId: () => null }, { mayHaveCommand: () => false }]) {
    const { tick, log } = setUp(overrides);
    await tick();
    assert.deepEqual(log, []);
  }
});

test('명령을 기다리는 동안 화면이 닫히면 실행하지 않음', async () => {
  let isOpen = true;
  const { tick, log } = setUp({
    isActive: () => isOpen,
    claim: async () => {
      isOpen = false;
      return { commandId: 10, type: 'READ' };
    },
  });
  await tick();
  assert.deepEqual(log, []);
});

test('작업이 모두 끝나면 페이지를 닫고, 승인을 기다리는 동안에는 닫지 않음', async () => {
  const ended = setUp({ getActiveTasks: () => [] });
  await ended.tick();
  assert.deepEqual(ended.log, ['close']);

  const waiting = setUp({ mayHaveCommand: () => false });
  await waiting.tick();
  assert.deepEqual(waiting.log, []);
});

test('멈춘 작업만 있으면 명령을 가져오지 않고, 다른 작업이 있으면 가져옴', async () => {
  const isStopped = (taskId) => taskId === 1;
  const stopped = setUp({ getActiveTasks: () => [{ taskId: 1 }], isStopped });
  await stopped.tick();
  assert.deepEqual(stopped.log, []);

  const other = setUp({ getActiveTasks: () => [{ taskId: 1 }, { taskId: 2 }], isStopped });
  await other.tick();
  assert.deepEqual(other.log, ['claim 7', 'execute 10', 'send 10', 'clear']);
});

test('명령을 가져오는 동안 멈추면 실행하지 않고 결과도 보내지 않음', async () => {
  let isStopped = false;
  const { tick, log } = setUp({
    isCommandStopped: () => isStopped,
    claim: async () => {
      isStopped = true;
      return { commandId: 10, taskId: 1, type: 'CLICK' };
    },
  });
  await tick();
  assert.deepEqual(log, []);
});
