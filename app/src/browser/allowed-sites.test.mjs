import assert from 'node:assert/strict';
import { test } from 'node:test';
import { loadTs } from '../../scripts/load-ts.mjs';

// 서버와 WebView만 가짜로 두고, 명령을 받아 확인하고 결과를 보내는 과정을 이어서 시험
const { checkBeforeRun } = await loadTs(new URL('./check-command.ts', import.meta.url));
const { createCommandLoop } = await loadTs(new URL('./command-loop.ts', import.meta.url));
const { fetchPermission, mayHaveCommand } = await loadTs(new URL('./command-permission.ts', import.meta.url));
const { createTaskStops } = await loadTs(new URL('../chat/task-stops.ts', import.meta.url));
const { runOnce } = await loadTs(new URL('./command-record.ts', import.meta.url));

const NOW = Date.parse('2026-12-31T12:00:00+09:00');
const SITE = 'https://example.com';
const TASK = { taskId: 1, status: 'EXECUTING', planVersion: 2, reconciliationRequired: false };
const DONE = { status: 'DONE', errorCode: null, screen: { text: '화면' } };
const NOT_ALLOWED = { status: 'FAILED', errorCode: 'SITE_NOT_ALLOWED', screen: null };

const READ = {
  commandId: 10,
  taskId: 1,
  type: 'READ',
  isWrite: false,
  planVersion: null,
  siteOrigin: SITE,
  url: null,
  expectedValues: null,
  expectedTarget: null,
  expiresAt: '2026-12-31T12:00:30+09:00',
};
const OPEN = { ...READ, type: 'OPEN', url: `${SITE}/apply` };
const INPUT = { ...READ, type: 'INPUT', isWrite: true, planVersion: 2 };

function toSites(origins) {
  return origins.map((siteOrigin, index) => ({
    siteId: index + 1,
    siteOrigin,
    allowedAt: '2026-12-31T11:00:00+09:00',
  }));
}

// 결과를 받을 때까지 같은 명령을 다시 주는 가짜 서버. origins와 isDown은 시험 중에 바꿀 수 있음
function setUp(commands, origins) {
  const server = { origins, isDown: false, isStopped: false, lookups: 0, started: [], ran: [], sent: [] };
  server.isCommandStopped = () => server.isStopped;
  const queue = [...commands];
  const results = new Map();
  const records = {
    findResult: (id) => results.get(id) ?? null,
    hasStarted: (id) => server.started.includes(id),
    saveStarted: ({ commandId }) => server.started.push(commandId),
    saveResult: (id, result) => results.set(id, result),
  };
  const source = {
    isCommandStopped: (command) => server.isCommandStopped(command),
    getActiveTasks: async () => [TASK],
    getAllowedSites: async () => {
      server.lookups += 1;
      server.onLookup?.();
      if (server.isDown) {
        throw new Error('서버에 연결하지 못했어요.');
      }
      return toSites(server.origins);
    },
  };
  const tick = createCommandLoop({
    getDeviceId: () => 7,
    getActiveTasks: () => [TASK],
    mayHaveCommand,
    isStopped: () => server.isStopped,
    isCommandStopped: (command) => server.isCommandStopped(command),
    claim: async () => queue[0] ?? null,
    execute: (command) =>
      runOnce(
        command,
        records,
        () =>
          checkBeforeRun(command, {
            waitForPage: async () => true,
            getPermission: () => fetchPermission(command, source),
            hasPage: () => true,
            deadline: NOW + 27_000,
            now: () => NOW,
          }),
        async () => {
          server.ran.push(command.commandId);
          return DONE;
        },
      ),
    send: async (deviceId, commandId, result) => {
      server.sent.push([commandId, result]);
      queue.shift();
    },
    findUnsent: () => null,
    clearSaved: async () => {},
    isActive: () => true,
    closePage: () => {},
    onStatus: () => {},
  });
  return { tick, server };
}

for (const command of [OPEN, READ, INPUT]) {
  test(`허용한 사이트의 ${command.type}은 실행`, async () => {
    const { tick, server } = setUp([command], ['https://other.example', SITE]);
    await tick();
    assert.deepEqual(server.ran, [10]);
    assert.deepEqual(server.sent, [[10, DONE]]);
  });

  test(`허용하지 않은 사이트의 ${command.type}은 실행하지 않고 SITE_NOT_ALLOWED`, async () => {
    for (const origins of [[], ['https://other.example'], ['http://example.com'], [`${SITE}:8443`]]) {
      const { tick, server } = setUp([command], origins);
      await tick();
      assert.deepEqual(server.ran, [], origins.join());
      assert.deepEqual(server.started, [], origins.join());
      assert.deepEqual(server.sent, [[10, NOT_ALLOWED]], origins.join());
    }
  });
}

test('허용을 해제한 뒤 받은 명령은 실행하지 않음', async () => {
  const { tick, server } = setUp([READ, { ...INPUT, commandId: 11 }], [SITE]);
  await tick();
  server.origins = [];
  await tick();
  assert.deepEqual(server.ran, [10]);
  assert.deepEqual(server.sent, [[10, DONE], [11, NOT_ALLOWED]]);
  assert.equal(server.lookups, 2); // 앞에서 조회한 목록을 다시 쓰지 않음
});

test('사이트를 조회하지 못하면 결과를 보내지 않고, 같은 명령을 다시 받아 실행', async () => {
  const { tick, server } = setUp([INPUT], [SITE]);
  server.isDown = true;
  await assert.rejects(tick());
  assert.deepEqual(server.ran, []);
  assert.deepEqual(server.started, []); // STARTED가 남으면 다시 받았을 때 RESULT_UNKNOWN이 됨
  assert.deepEqual(server.sent, []);

  server.isDown = false;
  await tick();
  assert.deepEqual(server.ran, [10]);
  assert.deepEqual(server.sent, [[10, DONE]]);
});

test('작업은 쓰기일 때만 조회하고, 조회하지 못하면 사이트를 허용했어도 Error 발생', async () => {
  const source = {
    isCommandStopped: () => false,
    getActiveTasks: async () => {
      throw new Error('서버에 연결하지 못했어요.');
    },
    getAllowedSites: async () => toSites([SITE]),
  };
  assert.deepEqual(await fetchPermission(READ, source), {
    taskId: null,
    approvedPlanVersion: null,
    allowedOrigins: [SITE],
  });
  await assert.rejects(fetchPermission(INPUT, source));
});

test('실행 직전의 조회 중에 멈추면 누르지 않고, 시작한 기록과 결과도 남기지 않음', async () => {
  for (const command of [OPEN, READ, INPUT]) {
    const { tick, server } = setUp([command], [SITE]);
    server.onLookup = () => {
      server.isStopped = true;
    };
    await assert.rejects(tick());
    await tick(); // 그 뒤에도 가져오지 않음
    assert.deepEqual([server.ran, server.started, server.sent], [[], [], []], command.type);
    assert.equal(server.lookups, 1, command.type);
  }
});

test('실행 직전의 조회 중에 멈추고 취소까지 끝나도 쓰기는 실행하지 않음', async () => {
  const canceled = { ...TASK, status: 'CANCELED', reconciliationRequired: true };
  // 확인할 것이 남으면 CANCELED로 목록에 있고, 없으면 목록에서 빠짐
  for (const activeTasks of [[canceled], []]) {
    const { tick, server } = setUp([INPUT], [SITE]);
    const stops = createTaskStops(new Map(), { save() {}, remove() {} }, () => {});
    let latest = [TASK];
    server.isCommandStopped = (command) => stops.isCommandStopped(command, latest);
    server.onLookup = () => {
      stops.start(1);
      latest = activeTasks;
      stops.forgetEnded({ messages: [{ taskId: 1 }], activeTasks });
    };
    await assert.rejects(tick());
    assert.deepEqual([server.ran, server.started, server.sent], [[], [], []]);
  }
});
