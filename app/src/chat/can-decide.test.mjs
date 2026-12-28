import assert from 'node:assert/strict';
import { test } from 'node:test';
import { loadTs } from '../../scripts/load-ts.mjs';

const { canDecide } = await loadTs(new URL('./can-decide.ts', import.meta.url));

const PLAN = { id: 101, taskId: 35, type: 'PLAN', payload: { planVersion: 2 } };
const TASK = { taskId: 35, status: 'AWAITING_APPROVAL', planVersion: 2 };

const CASES = [
  ['승인을 기다리는 제안', PLAN, [TASK], true],
  ['다른 작업과 함께 있는 제안', PLAN, [{ ...TASK, taskId: 34, planVersion: 1 }, TASK], true],

  ['끝난 작업의 제안', PLAN, [], false],
  ['새 제안으로 바뀐 지난 제안', PLAN, [{ ...TASK, planVersion: 3 }], false],
  ['버전이 같은 다른 작업의 제안', PLAN, [{ ...TASK, taskId: 36 }], false],
  ['이미 승인해 실행 중인 제안', PLAN, [{ ...TASK, status: 'EXECUTING' }], false],
  ['제안이 아닌 메시지', { ...PLAN, type: 'TEXT', payload: null }, [TASK], false],
];

for (const [name, message, activeTasks, expected] of CASES) {
  test(`누를 수 있는 카드: ${name}`, () => {
    assert.equal(canDecide(message, activeTasks), expected);
  });
}
