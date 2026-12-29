import assert from 'node:assert/strict';
import { test } from 'node:test';
import { loadTs } from '../../scripts/load-ts.mjs';

const { isReflected, toRequest } = await loadTs(new URL('./is-reflected.ts', import.meta.url));

const TASK = { taskId: 1, planVersion: 2, pendingMessageId: null };
const chat = (activeTasks, messages = []) => ({ hasMore: false, messages, activeTasks });

test('승인은 그 제안을 더 기다리지 않으면 반영된 것으로 봄', () => {
  const sent = { type: 'DECISION', taskId: 1, planVersion: 2 };
  assert.equal(isReflected(sent, chat([{ ...TASK, status: 'AWAITING_APPROVAL' }])), false);
  assert.equal(isReflected(sent, chat([{ ...TASK, status: 'APPROVED' }])), true);
  assert.equal(isReflected(sent, chat([])), true);
});

test('고른 선택지는 그 카드를 더 기다리지 않으면 반영된 것으로 봄', () => {
  const sent = { type: 'ANSWER', taskId: 1, messageId: 10, text: null };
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

test('글로 쓴 답은 내 메시지로 남았을 때만 반영된 것으로 봄', () => {
  const sent = { type: 'ANSWER', taskId: 1, messageId: 10, text: '내일' };
  const mine = { id: 11, taskId: 1, role: 'USER', content: '내일' };
  assert.equal(isReflected(sent, chat([], [mine])), true);
  // 만료되거나 취소돼 카드를 더 기다리지 않아도 답은 전달되지 않음
  assert.equal(isReflected(sent, chat([], [{ ...mine, role: 'AGENT', content: '답이 없어서 끝냈어요.' }])), false);
  assert.equal(isReflected(sent, chat([], [{ ...mine, taskId: 2 }])), false);
  assert.equal(isReflected(sent, chat([], [{ ...mine, id: 9 }])), false); // 질문보다 먼저 쓴 글
});

test('대화를 받기 전에는 요청을 보내지 않고, 받은 뒤에는 마지막 메시지 다음부터 확인', () => {
  assert.equal(toRequest('신청해 줘', null), null);
  assert.equal(toRequest('신청해 줘', chat([])).afterId, 0);

  const old = { id: 5, role: 'USER', content: '신청해 줘' };
  const sent = toRequest('신청해 줘', chat([], [old]));
  assert.equal(isReflected(sent, chat([], [old])), false);
  assert.equal(isReflected(sent, chat([], [old, { ...old, id: 6 }])), true);
});
