import assert from 'node:assert/strict';
import { test } from 'node:test';
import { loadTs } from '../../scripts/load-ts.mjs';

const { createTaskStops, toSavedStates } = await loadTs(new URL('./task-stops.ts', import.meta.url));

const TASKS = [
  { taskId: 1, status: 'EXECUTING' },
  { taskId: 2, status: 'PLANNING' },
];

// saved: 폰에 남은 기록. 같은 값을 다시 넘기면 앱을 껐다 켠 것
function setUp(saved = new Set()) {
  const shown = { states: new Map() };
  const records = {
    findAll: () => [...saved],
    save: (taskId) => saved.add(taskId),
    remove: (taskId) => saved.delete(taskId),
  };
  const stops = createTaskStops(toSavedStates(records), records, (states) => {
    shown.states = states;
  });
  return { stops, shown, saved };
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

test('취소된 작업이면 확인용 READ만 실행', () => {
  const { stops } = setUp();
  const canceled = [{ taskId: 1, status: 'CANCELED' }];
  const isStopped = (type, tasks) => stops.isCommandStopped({ taskId: 1, type }, tasks);
  assert.equal(isStopped('CLICK', canceled), false); // 이 폰에서 멈추지 않은 작업은 서버의 상태로 판단
  stops.start(1);
  assert.equal(isStopped('READ', TASKS), true);
  assert.equal(isStopped('READ', canceled), false);
  for (const type of ['OPEN', 'SCROLL', 'INPUT', 'CLICK']) {
    assert.equal(isStopped(type, canceled), true, type);
  }
});

test('앱을 껐다 켜도 계속 막고, 이어서 하기를 고르면 기록을 지움', () => {
  const { stops, saved } = setUp();
  stops.start(1); // 답을 받기 전에 앱이 꺼짐

  const reopened = setUp(saved);
  assert.equal(reopened.stops.isStopped(1, TASKS), true);
  assert.equal(reopened.stops.isStopped(2, TASKS), false);
  assert.equal(reopened.stops.start(1), true); // 다시 멈출 수 있음
  reopened.stops.fail(1);
  reopened.stops.release(1);
  assert.equal(setUp(saved).stops.isStopped(1, TASKS), false);
});

test('끝난 것을 확인한 작업의 기록만 지우고, 앱을 켠 동안에는 계속 막음', () => {
  const { stops, saved } = setUp();
  stops.start(1);
  const messages = [{ taskId: 1 }];
  stops.forgetEnded({ messages, activeTasks: TASKS });
  assert.deepEqual([...saved], [1]);
  stops.forgetEnded({ messages: [], activeTasks: [] }); // 다른 계정의 대화
  assert.deepEqual([...saved], [1]);
  stops.forgetEnded({ messages, activeTasks: [] });
  assert.deepEqual([...saved], []);
  assert.equal(stops.isCommandStopped({ taskId: 1, type: 'CLICK' }, []), true);
});
