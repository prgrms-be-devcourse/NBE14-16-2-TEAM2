import assert from 'node:assert/strict';
import { test } from 'node:test';
import { loadTs } from '../../scripts/load-ts.mjs';

const { openNext } = await loadTs(new URL('./open-page.ts', import.meta.url));

test('응답이 없던 주소를 다시 열어도 새 번호를 줌', () => {
  const first = openNext(null, 'http://localhost:8090/');
  const second = openNext(first, 'http://localhost:8090/');
  assert.notEqual(second.id, first.id);
  assert.equal(second.url, first.url);
});
