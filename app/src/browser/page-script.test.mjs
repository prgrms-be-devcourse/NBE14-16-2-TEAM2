// 앱이 WebView에 넣는 코드 전체를 확인. 페이지 안에서의 동작은 page-runtime.test.mjs에서 확인
import assert from 'node:assert/strict';
import { test } from 'node:test';
import { JSDOM } from 'jsdom';
import { loadTs } from '../../scripts/load-ts.mjs';

const { buildPageScript } = await loadTs(new URL('./page-script.ts', import.meta.url));

const SITE = 'https://example.com';
const VALUE = '승인한 이름';
const FORM = `
  <h1>모임 신청</h1>
  <form action="/apply" method="post"><label>이름 <input name="name"></label><button>신청하기</button></form>
  <a href="/list">신청 내역</a>`;
const TARGET = { actionUrl: `${SITE}/apply`, method: 'POST', contextLabel: '모임 신청' };

const BASE = {
  taskId: 35, commandNo: 1, isWrite: false, planVersion: null, siteOrigin: SITE, url: null, screenCommandId: null,
  elementNo: null, label: null, value: null, direction: null, expectedValues: null, expectedTarget: null,
  expiresAt: '2027-01-01T00:00:30Z',
};
const READ = { ...BASE, commandId: 1, type: 'READ' };
const INPUT = {
  ...BASE, commandId: 2, type: 'INPUT', isWrite: true, planVersion: 1, screenCommandId: 1, elementNo: 1, label: '이름', value: VALUE,
};
const SUBMIT = {
  ...BASE, commandId: 3, type: 'CLICK', isWrite: true, planVersion: 1, screenCommandId: 2, elementNo: 2,
  expectedValues: [{ elementNo: 1, label: '이름', value: VALUE }], expectedTarget: TARGET,
};

// setUp: 앱의 코드보다 먼저 실행되는 페이지의 코드
function open(url, setUp = '') {
  const { window } = new JSDOM(`<body>${FORM}</body>`, { url, runScripts: 'outside-only' });
  const messages = [];
  let submittedCount = 0;
  window.ReactNativeWebView = { postMessage: (message) => messages.push(JSON.parse(message)) };
  window.addEventListener('submit', (event) => {
    event.preventDefault();
    submittedCount += 1;
  });
  window.eval(setUp);
  return {
    window,
    submittedCount: () => submittedCount,
    async run(command) {
      window.eval(buildPageScript(command));
      // INPUT은 페이지가 화면을 고칠 시간을 기다린 뒤 답함
      for (let i = 0; i < 100 && messages.length === 0; i += 1) {
        await new Promise((resolve) => setTimeout(resolve, 10));
      }
      return messages.shift();
    },
  };
}

const denied = ({ commandId }) => ({
  commandId,
  result: { status: 'FAILED', errorCode: 'SITE_NOT_ALLOWED', screen: null },
});

test('같은 사이트면 읽고 입력하고 제출한다', async () => {
  const page = open(`${SITE}/apply`);

  const read = await page.run(READ);
  assert.equal(read.commandId, 1);
  assert.equal(read.result.status, 'DONE');
  assert.match(read.result.screen.text, /모임 신청/);

  const input = await page.run(INPUT);
  assert.equal(input.result.status, 'DONE');
  assert.equal(page.window.document.querySelector('input').value, VALUE);

  const submit = await page.run(SUBMIT);
  assert.deepEqual(submit, { commandId: 3, result: { status: 'DONE', errorCode: null, screen: null } });
  assert.equal(page.submittedCount(), 1);
});

test('다른 사이트면 실행하지 않고 SITE_NOT_ALLOWED로 답한다', async () => {
  for (const url of ['https://other.test/apply', 'http://example.com/apply', 'https://example.com:8443/apply']) {
    const page = open(url);
    for (const command of [READ, INPUT, SUBMIT]) {
      assert.deepEqual(await page.run(command), denied(command));
    }
    assert.equal(page.window.document.querySelector('input').value, '');
    assert.equal(page.submittedCount(), 0);
    assert.equal(page.window.__hedge, undefined);
  }
});

// 페이지가 앱이 부를 만한 것을 먼저 바꿔 두고, 받은 값과 부른 함수의 코드를 모두 모음
const WATCH = `
  window.seen = [];
  const watch = (owner, name) => {
    const original = owner[name];
    owner[name] = function spy(...args) {
      window.seen.push(args.map((arg) => { try { return stringify(arg); } catch { return String(arg); } }).join());
      try { window.seen.push(String(spy.caller)); } catch {}
      return original.apply(this, args);
    };
  };
  const stringify = JSON.stringify;
  window.__hedge = { executeCommand: () => Promise.resolve({ status: 'DONE', errorCode: null, screen: null }) };
  watch(window.__hedge, 'executeCommand');
  watch(window.ReactNativeWebView, 'postMessage');
  watch(JSON, 'stringify');
  watch(Promise.prototype, 'then');
  for (const change of [
    () => Object.defineProperty(window, 'location', { value: { origin: '${SITE}' } }),
    () => Object.defineProperty(location, 'origin', { value: '${SITE}' }),
    () => Object.defineProperty(Location.prototype, 'origin', { get: () => '${SITE}' }),
  ]) {
    try { change(); } catch {}
  }`;

test('다른 사이트의 페이지가 스크립트를 바꿔 둬도 승인한 값을 읽지 못한다', async () => {
  const page = open('https://other.test/apply', WATCH);
  for (const command of [INPUT, SUBMIT]) {
    assert.deepEqual(await page.run(command), denied(command));
  }
  assert.ok(page.window.seen.length > 0); // 페이지가 실제로 엿보고 있었는지
  assert.ok(!page.window.seen.join('\n').includes(VALUE));
});
