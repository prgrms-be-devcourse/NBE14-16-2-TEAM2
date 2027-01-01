import assert from 'node:assert/strict';
import { test } from 'node:test';
import { loadTs } from '../../scripts/load-ts.mjs';

const { createTaskStops } = await loadTs(new URL('./task-stops.ts', import.meta.url));

const TASKS = [
  { taskId: 1, status: 'EXECUTING' },
  { taskId: 2, status: 'PLANNING' },
];

function setUp() {
  const shown = { states: new Map() };
  const stops = createTaskStops((states) => {
    shown.states = states;
  });
  return { stops, shown };
}

test('누른 즉시 그 작업만 막고, 요청하는 동안 다시 누를 수 없음', () => {
  const { stops, shown } = setUp();
  assert.equal(stops.isStopped(1, TASKS), false);
  assert.equal(stops.start(1), true);
  assert.equal(stops.start(1), false);
  assert.equal(stops.isStopped(1, TASKS), true);
  assert.equal(stops.isStopped(2, TASKS), false);
  assert.equal(shown.states.get(1), 'stopping');
});

test('취소에 실패해도 계속 막고, 다시 누를 수 있음', () => {
  const { stops, shown } = setUp();
  stops.start(1);
  stops.fail(1);
  assert.equal(shown.states.get(1), 'failed');
  assert.equal(stops.isStopped(1, TASKS), true);
  assert.equal(stops.start(1), true);
  assert.equal(shown.states.get(1), 'stopping');
});

test('사용자가 이어서 하기를 고르면 더 막지 않음', () => {
  const { stops, shown } = setUp();
  stops.start(1);
  stops.fail(1);
  stops.release(1);
  assert.equal(stops.isStopped(1, TASKS), false);
  assert.equal(shown.states.size, 0);
});

test('서버가 취소한 작업의 확인용 읽기는 막지 않음', () => {
  const { stops } = setUp();
  stops.start(1);
  assert.equal(stops.isStopped(1, [{ taskId: 1, status: 'CANCELED' }]), false);
  assert.equal(stops.isStopped(1, []), true); // 목록을 받지 못했으면 막은 채로 둠
});
