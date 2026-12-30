import assert from 'node:assert/strict';
import { beforeEach, mock, test } from 'node:test';
import { loadTs } from '../../scripts/load-ts.mjs';

const { createChatPoller, needsPolling, POLL_MS } = await loadTs(
  new URL('./chat-poller.ts', import.meta.url),
);

const working = (status = 'EXECUTING') => ({ activeTasks: [{ status, reconciliationRequired: false }] });
const WAITING = working('AWAITING_APPROVAL');
const IDLE = { activeTasks: [] };

// replies를 차례로 돌려줌. Error면 실패
function createFixture(replies) {
  const seen = { loads: 0, loaded: [], failed: 0, isActive: true };
  const poller = createChatPoller({
    load: async () => {
      seen.loads += 1;
      const reply = await replies.shift();
      if (reply instanceof Error) {
        throw reply;
      }
      return reply;
    },
    isActive: () => seen.isActive,
    onLoaded: (conversation) => seen.loaded.push(conversation),
    onFailed: () => (seen.failed += 1),
  });
  return { poller, seen };
}

const flush = () => new Promise((resolve) => setImmediate(resolve));

async function wait(ms = POLL_MS) {
  mock.timers.tick(ms);
  await flush();
}

beforeEach(() => {
  mock.timers.reset();
  mock.timers.enable({ apis: ['setTimeout'] });
});

test('진행 중인 작업만 다시 조회하고, 답이나 승인을 기다리는 작업은 조회하지 않음', () => {
  const statuses = ['RECEIVED', 'PLANNING', 'AWAITING_INPUT', 'AWAITING_APPROVAL', 'AWAITING_APP', 'APPROVED', 'EXECUTING'];
  const pick = (reconciliationRequired) =>
    statuses.filter((status) => needsPolling({ status, reconciliationRequired }));
  assert.deepEqual(pick(false), ['RECEIVED', 'PLANNING', 'APPROVED', 'EXECUTING']);
  assert.deepEqual(pick(true), statuses.filter((status) => status !== 'AWAITING_APP'));
});

test('진행 중이면 2초마다 조회하고, 승인을 기다리면 멈춤', async () => {
  const { poller, seen } = createFixture([working('PLANNING'), WAITING]);
  await poller.start();
  await wait();
  assert.equal(seen.loads, 2);
  await wait(POLL_MS * 5);
  assert.equal(seen.loads, 2);
});

test('승인한 직후의 조회가 실패해도 성공할 때까지 이어서 조회', async () => {
  const { poller, seen } = createFixture([WAITING, new Error(), new Error(), working(), IDLE]);
  await poller.start();
  await poller.refresh();
  await wait();
  await wait();
  assert.equal(seen.failed, 2);
  assert.deepEqual(seen.loaded.at(-1), working());
  await wait();
  await wait(POLL_MS * 5);
  assert.equal(seen.loads, 5);
});

test('다른 탭에서 돌아왔을 때의 첫 조회가 실패해도 이어서 조회', async () => {
  const { poller, seen } = createFixture([working(), new Error(), working()]);
  await poller.start();
  poller.stop();
  await wait(POLL_MS * 5);
  assert.equal(seen.loads, 1);
  await poller.start();
  await wait();
  assert.equal(seen.loaded.length, 2);
});

test('앱이 뒤에 있으면 멈추고, 앞으로 오면 이어서 조회', async () => {
  const { poller, seen } = createFixture([working(), working()]);
  await poller.start();
  seen.isActive = false;
  await poller.refresh();
  await wait(POLL_MS * 5);
  assert.equal(seen.loads, 1);
  seen.isActive = true;
  await poller.refresh();
  assert.equal(seen.loads, 2);
});

test('다시 조회하면 먼저 시작한 조회의 늦은 답은 버림', async () => {
  const slow = Promise.withResolvers();
  const { poller, seen } = createFixture([slow.promise, IDLE]);
  poller.start();
  let freshCount = 0;
  await poller.refresh(() => (freshCount += 1));
  assert.equal(freshCount, 1);
  slow.resolve(WAITING);
  await flush();
  assert.deepEqual(seen.loaded, [IDLE]);
});

test('onFresh는 조회에 성공했을 때 한 번만 부름', async () => {
  const { poller } = createFixture([WAITING, new Error(), working(), working()]);
  await poller.start();
  let freshCount = 0;
  await poller.refresh(() => (freshCount += 1));
  assert.equal(freshCount, 0);
  await wait();
  assert.equal(freshCount, 1);
  await wait();
  assert.equal(freshCount, 1);
});
