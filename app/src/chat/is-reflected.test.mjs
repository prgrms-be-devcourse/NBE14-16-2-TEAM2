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

test('요청은 보낸 뒤에 생긴 작업의 첫 메시지일 때만 반영된 것으로 봄', () => {
  const sent = { type: 'REQUEST', text: '내일', afterId: 5, afterTaskId: 1 };
  const mine = { id: 6, taskId: 2, role: 'USER', content: '내일' };
  assert.equal(isReflected(sent, chat([], [mine])), true);
  assert.equal(isReflected(sent, chat([], [{ ...mine, role: 'AGENT' }])), false);
  assert.equal(isReflected(sent, chat([], [])), false);

  // 전부터 있던 작업의 질문에 같은 글로 답함
  assert.equal(isReflected(sent, chat([], [{ ...mine, taskId: 1 }])), false);

  // 그 뒤에 보낸 다른 요청의 질문에 같은 글로 답함
  const other = { id: 6, taskId: 2, role: 'USER', content: '신청해 줘' };
  const question = { id: 7, taskId: 2, role: 'AGENT', content: '언제가 좋아요?' };
  const reply = { ...mine, id: 8 };
  assert.equal(isReflected(sent, chat([], [other, question, reply])), false);
  // 그 뒤에 요청이 반영되면 확인됨
  assert.equal(isReflected(sent, chat([], [other, question, reply, { ...mine, id: 9, taskId: 3 }])), true);
});

test('보낸 뒤의 메시지를 빠짐없이 받지 못했으면 반영된 것으로 보지 않음', () => {
  const request = { type: 'REQUEST', text: '내일', afterId: 5, afterTaskId: 1 };
  const mine = { id: 9, taskId: 2, role: 'USER', content: '내일' };
  const cut = (messages) => ({ ...chat([], messages), hasMore: true });
  assert.equal(isReflected(request, cut([mine])), false);
  assert.equal(isReflected(request, cut([{ id: 5, taskId: 1, role: 'AGENT', content: '' }, mine])), true);

  const answer = { type: 'ANSWER', taskId: 2, messageId: 7, text: '내일' };
  assert.equal(isReflected(answer, cut([mine])), false);
  assert.equal(isReflected(answer, cut([{ id: 7, taskId: 2, role: 'AGENT', content: '' }, mine])), true);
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

test('같은 작업의 다른 카드에 같은 글로 답해도 앞 카드의 답으로 보지 않음', () => {
  const sent = { type: 'ANSWER', taskId: 1, messageId: 10, text: '내일' };
  const other = { id: 11, taskId: 1, role: 'USER', content: '모레' }; // 10번 카드가 실제로 받은 답
  const next = { id: 12, taskId: 1, role: 'AGENT', content: '언제까지 할까요?' };
  const same = { id: 13, taskId: 1, role: 'USER', content: '내일' };
  assert.equal(isReflected(sent, chat([], [other, next, same])), false);
  assert.equal(isReflected({ ...sent, messageId: 12 }, chat([], [other, next, same])), true);
});

test('대화를 받기 전에는 요청을 보내지 않고, 받은 뒤에는 마지막 메시지 다음부터 확인', () => {
  assert.equal(toRequest('신청해 줘', null), null);
  assert.equal(toRequest('신청해 줘', chat([])).afterId, 0);

  const old = { id: 5, taskId: 1, role: 'USER', content: '신청해 줘' };
  const sent = toRequest('신청해 줘', chat([], [old]));
  assert.equal(isReflected(sent, chat([], [old])), false);
  assert.equal(isReflected(sent, chat([], [old, { ...old, id: 6, taskId: 2 }])), true);

  // 메시지가 화면에서 밀려났어도 진행 중인 작업은 전부터 있던 작업
  assert.equal(toRequest('신청해 줘', chat([{ ...TASK, taskId: 3 }], [old])).afterTaskId, 3);
});

test('취소는 작업이 목록에서 빠졌거나 CANCELED이면 반영된 것으로 봄', () => {
  const sent = { type: 'CANCEL', taskId: 1 };
  assert.equal(isReflected(sent, chat([{ ...TASK, status: 'EXECUTING' }])), false);
  assert.equal(isReflected(sent, chat([{ ...TASK, status: 'AWAITING_APP' }])), false);
  assert.equal(isReflected(sent, chat([{ ...TASK, status: 'CANCELED' }])), true);
  assert.equal(isReflected(sent, chat([{ ...TASK, taskId: 2, status: 'EXECUTING' }])), true);
});
