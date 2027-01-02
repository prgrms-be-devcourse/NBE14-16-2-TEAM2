import assert from 'node:assert/strict';
import { beforeEach, test } from 'node:test';
import { loadTs } from '../../scripts/load-ts.mjs';

const { createRequestKeys } = await loadTs(new URL('./request-key.ts', import.meta.url));

const SENT = { type: 'REQUEST' }; // 반영됐는지 모르는 요청의 기록

let keys;
beforeEach(() => {
  let count = 0;
  keys = createRequestKeys(() => `key-${(count += 1)}`);
});

test('반영됐는지 모르는 요청을 다시 보내면 같은 키를 씀', () => {
  const first = keys.start('A');
  keys.finish(first, SENT);
  assert.equal(keys.start('A').key, first.key);
});

test('결과를 아는 요청을 다시 보내면 새 키를 씀', () => {
  const first = keys.start('A');
  keys.finish(first, null);
  assert.notEqual(keys.start('A').key, first.key);
});

test('A의 응답을 못 받고 B가 성공하거나 실패해도 A는 같은 키를 씀', () => {
  const a = keys.start('A');
  keys.finish(a, SENT);
  const b = keys.start('B');
  keys.finish(b, null);
  const c = keys.start('C');
  keys.finish(c, SENT);
  assert.notEqual(b.key, a.key);
  assert.equal(keys.start('A').key, a.key);
  assert.equal(keys.start('C').key, c.key);
});

test('동시에 보낸 요청은 끝나는 순서와 관계없이 서로의 키를 지우지 않음', () => {
  const a = keys.start('A');
  const b = keys.start('B');
  keys.finish(b, null);
  keys.finish(a, SENT);
  assert.equal(keys.start('A').key, a.key);
  assert.notEqual(keys.start('B').key, b.key);
});

test('같은 요청이 겹치면 같은 키를 쓰고, 하나라도 결과를 알면 키를 지움', () => {
  const first = keys.start('A');
  const second = keys.start('A');
  assert.equal(second.key, first.key);
  keys.finish(first, SENT);
  keys.finish(second, null);
  assert.notEqual(keys.start('A').key, first.key);
});

test('반영된 것을 확인하면 그 요청의 키만 지워, 같은 글도 새 요청으로 보냄', () => {
  const a = keys.start('A');
  keys.finish(a, { id: 'A' });
  const b = keys.start('B');
  keys.finish(b, { id: 'B' });
  keys.forget(({ id }) => id === 'A');
  assert.notEqual(keys.start('A').key, a.key);
  assert.equal(keys.start('B').key, b.key);
});

test('다시 보내는 중인 요청의 키는 지우지 않음', () => {
  const first = keys.start('A');
  keys.finish(first, SENT);
  keys.start('A');
  keys.forget(() => true);
  assert.equal(keys.start('A').key, first.key);
});
