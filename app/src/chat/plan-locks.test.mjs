import assert from 'node:assert/strict';
import { beforeEach, test } from 'node:test';
import { loadTs } from '../../scripts/load-ts.mjs';

const { createPlanLocks, toAnswerKey, toPlanKey } = await loadTs(new URL('./plan-locks.ts', import.meta.url));

const A = toPlanKey(1, 1);
const B = toPlanKey(2, 1);

let shown;
let locks;
beforeEach(() => {
  shown = new Set();
  locks = createPlanLocks((locked) => (shown = locked));
});

test('빠르게 두 번 눌러도 처음 한 번만 보냄', () => {
  assert.deepEqual([locks.lock(A), locks.lock(A)], [true, false]);
  assert.deepEqual([...shown], [A]);
});

test('다른 카드의 답이 먼저 와도 누른 카드는 풀리지 않음', () => {
  locks.lock(A);
  locks.lock(B);
  locks.unlock(B);
  assert.deepEqual([...shown], [A]);
  assert.equal(locks.lock(A), false);
  assert.equal(locks.lock(B), true);
});

test('같은 작업이어도 제안의 버전이 다르면 다른 카드로 봄', () => {
  locks.lock(A);
  assert.equal(locks.lock(toPlanKey(1, 2)), true);
});

test('답하는 카드와 승인 카드의 잠금은 서로 섞이지 않음', () => {
  locks.lock(toAnswerKey(1));
  assert.equal(locks.lock(toAnswerKey(1)), false);
  assert.equal(locks.lock(A), true);
  assert.equal(locks.lock(toAnswerKey(2)), true);
});
