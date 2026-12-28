import assert from 'node:assert/strict';
import { test } from 'node:test';
import { loadTs } from '../../scripts/load-ts.mjs';

const { toRequest } = await loadTs(new URL('./request-key.ts', import.meta.url));

const UNCLEAR = { key: 'old', content: '모임 신청해 줘' };
const createKey = () => 'new';

test('반영됐는지 모르는 요청을 다시 보내면 같은 키를 씀', () => {
  assert.equal(toRequest(UNCLEAR, '모임 신청해 줘', createKey).key, 'old');
});

test('내용이 다르거나 앞의 요청이 끝났으면 새 키를 씀', () => {
  assert.equal(toRequest(UNCLEAR, '모임 취소해 줘', createKey).key, 'new');
  assert.equal(toRequest(null, '모임 신청해 줘', createKey).key, 'new');
});
