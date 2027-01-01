// 신청서에 쓴 화면 스크립트를 고치지 않고 연습용 게시판과 예약 페이지(practice/)를 처리하는지 확인
import assert from 'node:assert/strict';
import { readFile } from 'node:fs/promises';
import { after, before, test } from 'node:test';
import { JSDOM } from 'jsdom';
import { createPracticeServer } from '../../../practice/server.mjs';
import { SOURCE } from '../../scripts/build-page-script.mjs';

const runtime = await readFile(SOURCE, 'utf8');
const server = createPracticeServer();
let origin;

before(async () => {
  await new Promise((resolve) => server.listen(0, '127.0.0.1', resolve));
  origin = `http://127.0.0.1:${server.address().port}`;
});

after(() => server.close());

// 페이지를 열고 제출하는 브라우저. 이동할 때마다 앱처럼 스크립트를 새로 넣음
function openBrowser() {
  let window;
  let cookie = '';
  let commandId = 0;
  let screen;
  let submission;
  let submittedCount = 0;

  async function go(url, options = {}) {
    const response = await fetch(url, { ...options, headers: { cookie }, redirect: 'manual' });
    cookie = response.headers.get('set-cookie')?.split(';')[0] ?? cookie;
    if (response.status === 303) {
      return go(new URL(response.headers.get('location'), url));
    }
    ({ window } = new JSDOM(await response.text(), { url: String(url), runScripts: 'outside-only' }));
    window.addEventListener('submit', (event) => {
      event.preventDefault();
      submittedCount += 1;
      const body = new URLSearchParams(Array.from(new window.FormData(event.target)));
      submission = go(event.target.action, { method: event.target.method, body });
    });
    window.eval(runtime);
  }

  async function send(command) {
    const result = JSON.parse(
      JSON.stringify(
        await window.__hedge.executeCommand({
          commandId: ++commandId,
          siteOrigin: origin,
          isWrite: command.type !== 'READ',
          ...command,
        }),
      ),
    );
    if (result.status === 'DONE' && result.screen) {
      screen = { ...result.screen, commandId };
    }
    return result;
  }

  const numberOf = (label) => screen.items.find((item) => item.label === label)?.elementNo;
  return {
    open: (path) => go(origin + path),
    document: () => window.document,
    submittedCount: () => submittedCount,
    submitted: () => submission, // 제출한 뒤의 페이지가 열릴 때까지 기다림
    read: async () => (await send({ type: 'READ' })).screen,
    input: (label, value) =>
      send({ type: 'INPUT', screenCommandId: screen.commandId, elementNo: numberOf(label), label, value }),
    // 승인한 값으로 제출하고, 페이지가 넘어갔으면 다 열릴 때까지 기다림
    async submit(label, approved) {
      const { elementNo, ...expectedTarget } = screen.submissionTargets.find(
        (target) => target.elementNo === numberOf(label),
      );
      const expectedValues = Object.entries(approved).map(([name, value]) => ({
        elementNo: numberOf(name), label: name, value,
      }));
      const result = await send({
        type: 'CLICK', screenCommandId: screen.commandId, elementNo, expectedTarget, expectedValues,
      });
      await submission;
      return result;
    },
  };
}

async function fillAndSubmit(browser, approved, button) {
  for (const [label, value] of Object.entries(approved)) {
    assert.equal((await browser.input(label, value)).status, 'DONE', label);
  }
  assert.deepEqual(await browser.submit(button, approved), { status: 'DONE', errorCode: null, screen: null });
}

// 완료 화면에 승인한 값이 모두 보이고 링크만 남았는지. 다시 열어도 같아야 함
async function assertResult(browser, { path, title, approved }) {
  const screen = await browser.read();
  assert.match(new URL(screen.url).pathname, path);
  assert.equal(screen.title, title);
  for (const value of Object.values(approved)) {
    assert.ok(screen.text.includes(value), value);
  }
  assert.deepEqual(screen.submissionTargets, []);
  assert.ok(screen.items.every(({ kind }) => kind === '링크'));

  await browser.open(new URL(screen.url).pathname);
  assert.equal((await browser.read()).text, screen.text);
}

test('게시판: 사용자가 로그인하면 이어서 글을 쓰고 결과를 다시 읽는다', async () => {
  const browser = openBrowser();
  await browser.open('/board/write');

  const login = await browser.read();
  assert.equal(new URL(login.url).pathname, '/board/login');
  assert.equal(login.hasPasswordField, true);
  assert.deepEqual(login.items.map(({ label }) => label), ['아이디', '로그인', '글 목록 보기']);

  // 로그인은 스크립트가 아니라 사용자가 직접 함. 입력한 비밀번호는 읽히지 않아야 함
  const password = browser.document().getElementById('password');
  browser.document().getElementById('id').value = 'hedge';
  password.value = 'practice1234';
  const filled = await browser.read();
  assert.ok(!JSON.stringify(filled).includes('practice1234'));
  // 승인을 받았더라도 비밀번호가 든 폼은 스크립트가 제출하지 않음
  assert.equal((await browser.submit('로그인', { 아이디: 'hedge' })).errorCode, 'VALUE_MISMATCH');
  assert.equal(browser.submittedCount(), 0);
  password.form.requestSubmit();
  await browser.submitted();

  const write = await browser.read();
  assert.equal(new URL(write.url).pathname, '/board/write');
  assert.equal(write.hasPasswordField, false);
  assert.deepEqual(write.submissionTargets, [
    { elementNo: 3, actionUrl: `${origin}/board/write`, method: 'POST', contextLabel: '자유 게시판 글쓰기' },
  ]);

  const approved = { 제목: '1월 모임 후기', 내용: '발표가 좋았습니다.' };
  await fillAndSubmit(browser, approved, '등록하기');
  await assertResult(browser, { path: /^\/board\/posts\/1$/, title: '글이 등록되었습니다', approved });
});

test('예약: 날짜와 시간을 골라 예약하고 결과를 다시 읽는다', async () => {
  const browser = openBrowser();
  await browser.open('/room/reserve');

  const screen = await browser.read();
  assert.deepEqual(screen.items.slice(0, 3), [
    { elementNo: 1, kind: '선택', label: '날짜' },
    { elementNo: 2, kind: '선택', label: '시간' },
    { elementNo: 3, kind: '버튼', label: '예약하기' },
  ]);
  assert.match(screen.text, /\[1\] 날짜 선택: 비어 있음/);
  assert.match(screen.text, /\[2\] 시간 선택: 비어 있음/);
  const date = screen.text.match(/날짜 선택: .*?고를 수 있는 값: (.+?) \|/)[1];

  const approved = { 날짜: date, 시간: '14:00' };
  await fillAndSubmit(browser, approved, '예약하기');
  await assertResult(browser, { path: /^\/room\/reservations\/1$/, title: '예약이 완료되었습니다', approved });
});

test('승인한 값과 화면의 값이 다르면 글쓰기도 예약도 제출하지 않는다', async () => {
  const browser = openBrowser();
  await browser.open('/room/reserve');
  await browser.read();
  await browser.input('시간', '15:00');
  assert.equal((await browser.submit('예약하기', { 시간: '14:00' })).errorCode, 'VALUE_MISMATCH');
  assert.equal((await browser.submit('예약하기', {})).errorCode, 'VALUE_MISMATCH');
  assert.equal(browser.submittedCount(), 0);
});
