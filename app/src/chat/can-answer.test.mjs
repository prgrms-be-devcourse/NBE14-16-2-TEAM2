import assert from 'node:assert/strict';
import { test } from 'node:test';
import { loadTs } from '../../scripts/load-ts.mjs';

const { canAnswer, findWaitingCard } = await loadTs(new URL('./can-answer.ts', import.meta.url));

const QUESTION = { id: 102, taskId: 35, type: 'QUESTION', payload: { options: [] } };
const TASK = { taskId: 35, status: 'AWAITING_INPUT', pendingMessageId: 102 };

const CASES = [
  ['답을 기다리는 질문', QUESTION, [TASK], true],
  ['답을 기다리는 사이트 허용', { ...QUESTION, type: 'SITE_PERMISSION' }, [TASK], true],
  ['답을 기다리는 직접 하기', { ...QUESTION, type: 'HANDOFF' }, [TASK], true],
  ['다른 작업과 함께 있는 질문', QUESTION, [{ ...TASK, taskId: 34, pendingMessageId: 90 }, TASK], true],

  ['끝난 작업의 질문', QUESTION, [], false],
  ['같은 작업의 지난 질문', QUESTION, [{ ...TASK, pendingMessageId: 105 }], false],
  ['이미 답해서 진행 중인 질문', QUESTION, [{ ...TASK, status: 'PLANNING', pendingMessageId: null }], false],
  ['답을 기다리는 상태가 아닌 작업', QUESTION, [{ ...TASK, status: 'PLANNING' }], false],
  [
    '승인을 기다리는 제안',
    { ...QUESTION, type: 'PLAN' },
    [{ ...TASK, status: 'AWAITING_APPROVAL', pendingMessageId: null }],
    false,
  ],
];

for (const [name, message, activeTasks, expected] of CASES) {
  test(`답할 수 있는 카드: ${name}`, () => {
    assert.equal(canAnswer(message, activeTasks), expected);
  });
}

test('기다리는 카드 중 가장 최근 것을 찾고, 다른 종류의 카드는 찾지 않음', () => {
  const next = { ...QUESTION, id: 110, taskId: 36 };
  const tasks = [TASK, { ...TASK, taskId: 36, pendingMessageId: 110 }];
  assert.equal(findWaitingCard('QUESTION', [QUESTION, next], tasks), next);
  assert.equal(findWaitingCard('QUESTION', [QUESTION, next], [TASK]), QUESTION);
  assert.equal(findWaitingCard('HANDOFF', [QUESTION, next], tasks), null);
  assert.equal(findWaitingCard('QUESTION', [QUESTION], []), null);
});
