import assert from 'node:assert/strict';
import { test } from 'node:test';
import { loadTs } from '../../scripts/load-ts.mjs';

const { isOutdated, isUnclear } = await loadTs(new URL('./action-failure.ts', import.meta.url));

test('서버가 409로 답하면 화면이 오래된 것으로 봄', () => {
  assert.equal(isOutdated(409), true);
});

test('다른 실패는 화면이 오래된 것이 아님', () => {
  for (const status of [null, 400, 401, 404, 500]) {
    assert.equal(isOutdated(status), false, String(status));
  }
});

test('응답이 없거나 서버 오류면 반영됐는지 알 수 없음', () => {
  assert.deepEqual([null, 500, 503].map(isUnclear), [true, true, true]);
  assert.deepEqual([400, 404, 409].map(isUnclear), [false, false, false]);
});
