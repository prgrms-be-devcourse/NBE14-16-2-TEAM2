import assert from 'node:assert/strict';
import { test } from 'node:test';
import { loadTs } from '../../scripts/load-ts.mjs';

const { isReflected } = await loadTs(new URL('./is-reflected.ts', import.meta.url));

const TASK = { taskId: 1, planVersion: 2, pendingMessageId: null };
const chat = (activeTasks, messages = []) => ({ hasMore: false, messages, activeTasks });

test('승인은 그 제안을 더 기다리지 않으면 반영된 것으로 봄', () => {
  const sent = { type: 'DECISION', taskId: 1, planVersion: 2 };
  assert.equal(isReflected(sent, chat([{ ...TASK, status: 'AWAITING_APPROVAL' }])), false);
  assert.equal(isReflected(sent, chat([{ ...TASK, status: 'APPROVED' }])), true);
  assert.equal(isReflected(sent, chat([])), true);
});

test('답은 그 카드를 더 기다리지 않으면 반영된 것으로 봄', () => {
  const sent = { type: 'ANSWER', messageId: 10, text: null };
  const waiting = { ...TASK, status: 'AWAITING_INPUT', pendingMessageId: 10 };
  assert.equal(isReflected(sent, chat([waiting])), false);
  assert.equal(isReflected(sent, chat([{ ...waiting, pendingMessageId: 12 }])), true);
  assert.equal(isReflected(sent, chat([{ ...TASK, status: 'PLANNING' }])), true);
});

test('요청은 보낸 뒤에 온 내 메시지가 있을 때만 반영된 것으로 봄', () => {
  const sent = { type: 'REQUEST', text: '신청해 줘', afterId: 5 };
  const mine = { id: 6, role: 'USER', content: '신청해 줘' };
  assert.equal(isReflected(sent, chat([], [mine])), true);
  assert.equal(isReflected(sent, chat([], [{ ...mine, id: 5 }])), false); // 전에 보낸 같은 글
  assert.equal(isReflected(sent, chat([], [{ ...mine, role: 'AGENT' }])), false);
  assert.equal(isReflected(sent, chat([], [])), false);
});
