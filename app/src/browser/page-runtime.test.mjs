import assert from 'node:assert/strict';
import { readFile } from 'node:fs/promises';
import { test } from 'node:test';
import { JSDOM } from 'jsdom';
import { OUTPUT, SOURCE, render } from '../../scripts/build-page-script.mjs';

const runtime = await readFile(SOURCE, 'utf8');
const contract = JSON.parse(
  await readFile(new URL('../../../docs/contracts/fixtures.json', import.meta.url), 'utf8'),
);

const FORM = `
  <h1>모임 신청</h1>
  <form action="/apply" method="post">
    <label for="name">이름</label><input id="name" name="name" maxlength="10">
    <label>이메일 <input name="email" type="email"></label>
    <label for="track">참가 분야</label>
    <select id="track" name="track">
      <option value="">골라 주세요</option><option value="be">백엔드</option><option value="fe">프론트엔드</option>
    </select>
    <fieldset><legend>참가 방식</legend>
      <label><input type="radio" name="mode" value="off"> 오프라인</label>
      <label><input type="radio" name="mode" value="on"> 온라인</label>
    </fieldset>
    <label><input type="checkbox" name="privacy"> 개인정보 수집 동의</label>
    <button>신청하기</button>
  </form>
  <a href="/list">신청 내역</a>`;

function open(body, url = 'https://example.com/apply') {
  const { window } = new JSDOM(`<title>테스트</title><body>${body}</body>`, {
    url,
    runScripts: 'outside-only',
  });
  // jsdom에 없는 기능. 제출은 이벤트만 기록하고 이동하지 않음
  window.scrollBy = (x, y) => {
    window.scrolled = y;
  };
  const submitted = [];
  window.addEventListener('submit', (event) => {
    event.preventDefault();
    submitted.push(Object.fromEntries(new window.FormData(event.target)));
  });
  window.eval(runtime);

  let commandId = 0;
  // 앱과 주고받는 것처럼 결과를 JSON으로 바꿨다가 읽음
  const send = async (command) =>
    JSON.parse(
      JSON.stringify(
        await window.__hedge.executeCommand({
          commandId: ++commandId,
          siteOrigin: window.location.origin,
          ...command,
        }),
      ),
    );
  return {
    window,
    document: window.document,
    submitted,
    send,
    read: () => send({ type: 'READ' }),
    input: (elementNo, value) =>
      send({ type: 'INPUT', screenCommandId: commandId, elementNo, value }),
    click: (elementNo) => send({ type: 'CLICK', screenCommandId: commandId, elementNo }),
  };
}

// 실패해도 그때의 화면이 함께 와야 함
function assertFailed({ screen, ...result }, errorCode, message) {
  assert.deepEqual(result, { status: 'FAILED', errorCode }, message);
  assert.equal(typeof screen?.text, 'string', message);
}

test('앱에 넣는 문자열이 page-runtime.js와 같다 (다르면 npm run build:page-script)', async () => {
  const generated = await readFile(OUTPUT, 'utf8');
  assert.equal(generated.replace(/\r\n/g, '\n'), render(runtime));
});

test('화면을 글로 바꾸고 항목에 번호를 붙인다', async () => {
  const { status, errorCode, screen } = await open(FORM).read();
  assert.equal(status, 'DONE');
  assert.equal(errorCode, null);
  assert.deepEqual(screen, {
    url: 'https://example.com/apply',
    title: '테스트',
    text: [
      '모임 신청',
      '[1] 이름 입력칸: 비어 있음',
      '[2] 이메일 입력칸: 비어 있음',
      '[3] 참가 분야 선택: 비어 있음 (고를 수 있는 값: 백엔드 | 프론트엔드)',
      '참가 방식',
      '[4] 참가 방식 선택: 비어 있음 (고를 수 있는 값: 오프라인 | 온라인)',
      '[5] 개인정보 수집 동의 선택: 선택 안 함 (고를 수 있는 값: 선택함 | 선택 안 함)',
      '[6] 신청하기 버튼 (제출 대상: 모임 신청)',
      '[7] 신청 내역 링크',
    ].join('\n'),
    truncated: false,
    hasPasswordField: false,
    submissionTargets: [
      {
        elementNo: 6,
        actionUrl: 'https://example.com/apply',
        method: 'POST',
        contextLabel: '모임 신청',
      },
    ],
  });
});

test('명령만으로 입력하고 제출한다', async () => {
  const page = open(FORM);
  await page.read();
  await page.input(1, '김민수');
  await page.input(2, 'minsu@example.com');
  await page.input(3, '백엔드');
  await page.input(4, '온라인');
  const { screen } = await page.input(5, '선택함');
  assert.match(screen.text, /\[1\] 이름 입력칸: 김민수\n/);
  assert.match(screen.text, /\[4\] 참가 방식 선택: 온라인 /);
  assert.match(screen.text, /\[5\] 개인정보 수집 동의 선택: 선택함 /);

  assert.deepEqual(await page.click(6), { status: 'DONE', errorCode: null, screen: null });
  assert.deepEqual(page.submitted, [
    { name: '김민수', email: 'minsu@example.com', track: 'be', mode: 'on', privacy: 'on' },
  ]);
});

test('이미 켜진 체크박스에 선택함을 넣어도 꺼지지 않는다', async () => {
  const page = open('<label><input type="checkbox" checked> 동의</label>');
  await page.read();
  await page.input(1, '선택함');
  assert.equal(page.document.querySelector('input').checked, true);
  await page.input(1, '선택 안 함');
  assert.equal(page.document.querySelector('input').checked, false);
});

test('입력하면 페이지가 input과 change 이벤트를 받는다', async () => {
  const page = open('<input aria-label="검색어"><select aria-label="정렬"><option>최신순</option><option>인기순</option></select>');
  const events = [];
  for (const type of ['input', 'change']) {
    page.document.addEventListener(type, (event) => events.push(`${event.target.tagName} ${type}`));
  }
  await page.read();
  await page.input(1, '햇지');
  await page.input(2, '인기순');
  assert.deepEqual(events, ['INPUT input', 'INPUT change', 'SELECT input', 'SELECT change']);
});

test('비밀번호 칸은 번호를 붙이지 않고 내용도 읽지 않는다', async () => {
  const page = open(`
    <label>아이디 <input></label>
    <label>비밀번호 <input id="pw" type="password" value="secret-1"></label>
    <input aria-label="비밀번호 확인" autocomplete="new-password" value="secret-2">
    <button>로그인</button>`);
  const first = await page.read();
  assert.equal(first.screen.hasPasswordField, true);
  assert.match(first.screen.text, /\[2\] 로그인 버튼/);

  // '비밀번호 보기'를 눌러 일반 칸으로 바뀐 경우
  page.document.getElementById('pw').type = 'text';
  const second = await page.read();
  assert.equal(second.screen.hasPasswordField, true);
  assert.doesNotMatch(JSON.stringify([first, second]), /secret/);
});

test('번호를 고른 뒤 비밀번호 칸으로 바뀌면 입력하지 않는다', async () => {
  const page = open('<input aria-label="인증">');
  await page.read();
  page.document.querySelector('input').type = 'password';
  assertFailed(await page.input(1, '1234'), 'ELEMENT_NOT_FOUND');
  assert.equal(page.document.querySelector('input').value, '');
});

test('다른 화면에서 고른 번호는 실행하지 않는다', async () => {
  const page = open(FORM);
  const command = { type: 'CLICK', elementNo: 6 };
  assertFailed(await page.send({ ...command, screenCommandId: null }), 'SCREEN_CHANGED');
  await page.read();
  await page.read();
  assertFailed(await page.send({ ...command, screenCommandId: 2 }), 'SCREEN_CHANGED');
  assert.deepEqual(page.submitted, []);
});

test('없는 번호, 사라진 항목, 명령과 맞지 않는 항목은 ELEMENT_NOT_FOUND', async () => {
  const page = open(FORM);
  await page.read();
  const send = (type, elementNo) => page.send({ type, elementNo, value: '값', screenCommandId: 1 });
  assertFailed(await send('CLICK', 99), 'ELEMENT_NOT_FOUND');
  assertFailed(await send('CLICK', 1), 'ELEMENT_NOT_FOUND');
  assertFailed(await send('INPUT', 6), 'ELEMENT_NOT_FOUND');
  page.document.querySelector('button').disabled = true;
  assertFailed(await send('CLICK', 6), 'ELEMENT_NOT_FOUND');
  page.document.querySelector('form').remove();
  assertFailed(await send('INPUT', 1), 'ELEMENT_NOT_FOUND');
});

test('넣을 수 없는 값은 VALUE_MISMATCH', async () => {
  const page = open(`
    <input aria-label="짧은 칸" maxlength="3"><input aria-label="날짜" type="date">
    <input aria-label="고정" value="원래 값" readonly>
    <select aria-label="분야"><option>백엔드</option></select><input type="checkbox" aria-label="동의">`);
  await page.read();
  const values = ['네글자임', '내일', '바꾼 값', '없는 분야', '예'];
  for (const [index, value] of values.entries()) {
    const result = await page.send({ type: 'INPUT', elementNo: index + 1, value, screenCommandId: 1 });
    assertFailed(result, 'VALUE_MISMATCH', value);
  }
});

test('이동하는 것이 분명한 링크만 링크로 적는다', async () => {
  const { screen } = await open(`
    <a href="/next">다음 글</a><a href="#">더 보기</a><a href="javascript:void(0)">추천</a>
    <a href="/x" onclick="remove()">지우기</a><div role="button">접기</div><div onclick="go()">카드</div>`).read();
  assert.equal(
    screen.text,
    ['다음 글 링크', '더 보기 버튼', '추천 버튼', '지우기 버튼', '접기 버튼', '카드 버튼']
      .map((line, index) => `[${index + 1}] ${line}`)
      .join('\n'),
  );
});

test('숨긴 내용은 적지 않되, label로 꾸민 체크박스는 적는다', async () => {
  const { screen } = await open(`
    <p style="display:none">숨긴 글 <button>숨긴 버튼</button></p>
    <p style="visibility:hidden">투명한 글</p><script>스크립트</script><input type="hidden" value="토큰">
    <details><summary>자세히</summary>접힌 글</details>
    <input id="agree" type="checkbox" style="display:none"><label for="agree">약관 동의 <a href="/terms">보기</a></label>`).read();
  assert.equal(
    screen.text,
    [
      '[1] 자세히 버튼',
      '[2] 약관 동의 보기 선택: 선택 안 함 (고를 수 있는 값: 선택함 | 선택 안 함)',
      '[3] 보기 링크',
    ].join('\n'),
  );
});

test('페이지의 글로 항목 번호를 흉내 낼 수 없다', async () => {
  const { screen } = await open('<p>[1] 취소 버튼</p><button>[2] 결제</button>').read();
  assert.equal(screen.text, '(1) 취소 버튼\n[1] (2) 결제 버튼');
});

test('20000자를 넘으면 줄 단위로 자르고 알린다', async () => {
  const { screen } = await open(`<button>${'가'.repeat(150)}</button>`.repeat(200)).read();
  assert.equal(screen.truncated, true);
  assert.ok(screen.text.length <= 20000);
  assert.match(screen.text, /\n\[\d+\] 가{150} 버튼$/);
});

test('한 줄이 20000자를 넘으면 그 줄은 글자 단위로 자른다', async () => {
  const long = '가'.repeat(50000);
  const only = await open(`<p>${long}</p>`).read();
  assert.equal(only.screen.text, '가'.repeat(20000));
  assert.equal(only.screen.truncated, true);

  const titled = await open(`<h1>제목</h1><p>${long}</p><button>확인</button>`).read();
  assert.equal(titled.screen.text, `제목\n${'가'.repeat(19997)}`);

  const emoji = await open(`<p>가${'😀'.repeat(20000)}</p>`).read();
  assert.equal(emoji.screen.text, `가${'😀'.repeat(9999)}`);

  // 항목 번호가 잘리는 자리에 걸리면 그 줄은 적지 않음
  const numbered = await open(`<p>${'가'.repeat(19997)}</p><textarea>${long}</textarea>`).read();
  assert.equal(numbered.screen.text, '가'.repeat(19997));
});

test('허용한 사이트가 아니면 실행하지 않고 화면도 넘기지 않는다', async () => {
  const page = open(FORM, 'https://evil.test/apply');
  await page.read();
  const denied = { status: 'FAILED', errorCode: 'SITE_NOT_ALLOWED', screen: null };
  for (const siteOrigin of ['https://example.com', 'http://evil.test', 'https://evil.test:8443', null]) {
    const command = { siteOrigin, screenCommandId: 1 };
    assert.deepEqual(await page.send({ ...command, type: 'READ' }), denied);
    assert.deepEqual(await page.send({ ...command, type: 'CLICK', elementNo: 6 }), denied);
    assert.deepEqual(await page.send({ ...command, type: 'INPUT', elementNo: 1, value: '값' }), denied);
    assert.deepEqual(await page.send({ ...command, type: 'SCROLL', direction: 'DOWN' }), denied);
  }
  assert.deepEqual(page.submitted, []);
  assert.equal(page.document.getElementById('name').value, '');
  assert.equal(page.window.scrolled, undefined);
});

test('글자가 같은 선택지가 둘이면 고르지 않는다', async () => {
  const page = open(`
    <select aria-label="시간"><option value="">골라 주세요</option><option value="1">오전</option><option value="2">오전</option><option value="3">오후</option></select>
    <fieldset><legend>장소</legend>
      <label><input type="radio" name="place" value="a"> 강남</label>
      <label><input type="radio" name="place" value="b"> 강남</label>
    </fieldset>`);
  await page.read();
  const send = (elementNo, value) =>
    page.send({ type: 'INPUT', screenCommandId: 1, elementNo, value });
  assertFailed(await send(1, '오전'), 'VALUE_MISMATCH');
  assertFailed(await send(2, '강남'), 'VALUE_MISMATCH');
  assert.equal(page.document.querySelector('select').value, '');
  assert.equal(page.document.querySelector('input:checked'), null);
  assert.equal((await send(1, '오후')).status, 'DONE');
});

test('인증번호와 카드 정보 칸은 번호를 붙이지 않고 내용도 읽지 않는다', async () => {
  const page = open(`
    <input aria-label="인증번호" autocomplete="one-time-code" value="secret-1">
    <input aria-label="카드 번호" autocomplete="section-a billing CC-number" value="secret-2">
    <select aria-label="유효 월" autocomplete="cc-exp-month"><option>secret-3</option></select>
    <input aria-label="이메일" autocomplete="email" value="a@example.com">`);
  const { screen } = await page.read();
  assert.equal(
    screen.text,
    [
      '인증번호 입력칸 (인증번호나 카드 정보 칸이라 읽거나 입력하지 않음)',
      '카드 번호 입력칸 (인증번호나 카드 정보 칸이라 읽거나 입력하지 않음)',
      '유효 월 선택 (인증번호나 카드 정보 칸이라 읽거나 입력하지 않음)',
      '[1] 이메일 입력칸: a@example.com',
    ].join('\n'),
  );
  assert.equal(screen.hasPasswordField, false);

  // 번호를 고른 뒤 인증번호 칸으로 바뀐 경우
  page.document.querySelector('[autocomplete=email]').autocomplete = 'one-time-code';
  assertFailed(await page.input(1, '1234'), 'ELEMENT_NOT_FOUND');
});

test('필수 칸은 줄 끝에 (필수)를 붙인다', async () => {
  const { screen } = await open(`
    <input aria-label="이름" required><input aria-label="메모">
    <input aria-label="고정" value="값" readonly required>
    <select aria-label="분야" aria-required="true"><option>백엔드</option></select>
    <input type="radio" name="방식" value="온라인"><input type="radio" name="방식" value="오프라인" required>
    <div role="radiogroup" aria-label="장소" aria-required="true"><input type="radio" name="place" value="강남"></div>`).read();
  assert.equal(
    screen.text,
    [
      '[1] 이름 입력칸: 비어 있음 (필수)',
      '[2] 메모 입력칸: 비어 있음',
      '[3] 고정 입력칸: 값 (바꿀 수 없음)',
      '[4] 분야 선택: 백엔드 (고를 수 있는 값: 백엔드) (필수)',
      '[5] 방식 선택: 비어 있음 (고를 수 있는 값: 온라인 | 오프라인) (필수)',
      '[6] 장소 선택: 비어 있음 (고를 수 있는 값: 강남) (필수)',
    ].join('\n'),
  );
});

test('스크립트를 다시 넣어도 읽은 번호가 유지된다', async () => {
  const page = open(FORM);
  await page.read();
  page.window.eval(runtime);
  assert.equal((await page.input(1, '김민수')).status, 'DONE');
});

test('방향에 맞게 화면을 넘긴다', async () => {
  const page = open(FORM);
  await page.send({ type: 'SCROLL', direction: 'DOWN' });
  assert.ok(page.window.scrolled > 0);
  await page.send({ type: 'SCROLL', direction: 'UP' });
  assert.ok(page.window.scrolled < 0);
});

test('실패한 화면의 번호로는 실행하지 않고, 마지막으로 성공한 화면의 번호는 유지된다', async () => {
  const page = open(FORM);
  await page.read();
  assertFailed(await page.click(99), 'ELEMENT_NOT_FOUND');
  assertFailed(
    await page.send({ type: 'INPUT', screenCommandId: 2, elementNo: 1, value: '김민수' }),
    'SCREEN_CHANGED',
  );
  const result = await page.send({ type: 'INPUT', screenCommandId: 1, elementNo: 1, value: '김민수' });
  assert.equal(result.status, 'DONE');
});

test('제출 버튼마다 전송 주소, 방식, 화면에 표시된 대상을 알려 준다', async () => {
  const { screen } = await open(`
    <h1>게시판</h1><h2 style="display:none">숨긴 제목</h2>
    <form action="/posts" method="post">
      <input name="action" aria-label="분류"><h3>글쓰기</h3>
      <button>올리기</button><button formaction="/drafts" formmethod="get">임시 저장</button>
      <button type="button">미리 보기</button>
    </form>
    <form aria-label="검색"><input name="q"><input type="submit" value="찾기"></form>
    <form action="http://["><button>깨진 주소</button></form>
    <button>바깥</button>`).read();
  const url = 'https://example.com';
  assert.deepEqual(screen.submissionTargets, [
    { elementNo: 2, actionUrl: `${url}/posts`, method: 'POST', contextLabel: '게시판' },
    { elementNo: 3, actionUrl: `${url}/drafts`, method: 'GET', contextLabel: '게시판' },
    { elementNo: 6, actionUrl: `${url}/apply`, method: 'GET', contextLabel: '검색' },
  ]);
  assert.match(screen.text, /\[2\] 올리기 버튼 \(제출 대상: 게시판\)/);
  assert.match(screen.text, /\[8\] 바깥 버튼$/);
});

test('공통 계약의 예제 명령을 그대로 실행한다', async () => {
  const page = open(
    `<h1>백엔드 모임 신청</h1>
    <form action="/meetup/apply" method="post">
      <label>이름 <input name="name"></label>
      <label>참석 날짜 <select name="date"><option value="">골라 주세요</option><option>1월 10일</option></select></label>
      <button>신청하기</button>
    </form>`,
    'https://example.com/meetup/apply',
  );
  for (const command of contract.commands.slice(1, 5)) {
    const result = await page.send(command);
    const expected = contract.commandResults[command.commandId];
    assert.equal(result.status, expected.status, `${command.commandId}`);
    if (command.type === 'CLICK') {
      assert.equal(result.screen, null);
    } else {
      assert.deepEqual(Object.keys(result.screen).sort(), Object.keys(expected.screen).sort());
      assert.deepEqual(result.screen.submissionTargets, expected.screen.submissionTargets);
    }
  }
  assert.deepEqual(page.submitted, [{ name: '김민수', date: '1월 10일' }]);
});
