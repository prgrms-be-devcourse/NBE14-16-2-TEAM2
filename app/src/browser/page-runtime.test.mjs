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
  let items = [];
  let targets = [];
  const targetOf = (no) => {
    const found = targets.find(({ elementNo }) => elementNo === no);
    return found
      ? { actionUrl: found.actionUrl, method: found.method, contextLabel: found.contextLabel }
      : null;
  };
  // 앱과 주고받는 것처럼 결과를 JSON으로 바꿨다가 읽음. 항목 이름과 제출 대상은 마지막으로 읽은 화면에서 가져옴
  const send = async (command) => {
    const result = JSON.parse(
      JSON.stringify(
        await window.__hedge.executeCommand({
          commandId: ++commandId,
          siteOrigin: window.location.origin,
          isWrite: command.type === 'INPUT' || command.type === 'CLICK',
          expectedTarget: command.type === 'CLICK' ? targetOf(command.elementNo) : null,
          label: command.type === 'INPUT' ? (items[command.elementNo - 1]?.label ?? null) : null,
          ...command,
        }),
      ),
    );
    if (result.status === 'DONE' && result.screen) {
      items = result.screen.items;
      targets = result.screen.submissionTargets;
    }
    return result;
  };
  return {
    window,
    document: window.document,
    submitted,
    send,
    read: () => send({ type: 'READ' }),
    input: (elementNo, value) =>
      send({ type: 'INPUT', screenCommandId: commandId, elementNo, value }),
    click: (elementNo, expectedValues) =>
      send({ type: 'CLICK', screenCommandId: commandId, elementNo, expectedValues }),
  };
}

// 실패해도 그때의 화면이 함께 와야 함
function assertFailed({ screen, ...result }, errorCode, message) {
  assert.deepEqual(result, { status: 'FAILED', errorCode }, message);
  assert.equal(typeof screen?.text, 'string', message);
}

// FORM에 넣을 값을 승인한 것
const APPROVED = [
  { elementNo: 1, label: '이름', value: '김민수' },
  { elementNo: 2, label: '이메일', value: 'minsu@example.com' },
  { elementNo: 3, label: '참가 분야', value: '백엔드' },
  { elementNo: 4, label: '참가 방식', value: '온라인' },
  { elementNo: 5, label: '개인정보 수집 동의', value: '선택함' },
];

// 승인한 값을 모두 입력해 제출만 남은 화면
async function openFilled(extra = '') {
  const page = open(FORM.replace('<button>', `${extra}<button>`));
  await page.read();
  for (const { elementNo, value } of APPROVED) {
    assert.equal((await page.input(elementNo, value)).status, 'DONE');
  }
  return page;
}

const DONE = { status: 'DONE', errorCode: null, screen: null };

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
    items: [
      { elementNo: 1, kind: '입력칸', label: '이름' },
      { elementNo: 2, kind: '입력칸', label: '이메일' },
      { elementNo: 3, kind: '선택', label: '참가 분야' },
      { elementNo: 4, kind: '선택', label: '참가 방식' },
      { elementNo: 5, kind: '선택', label: '개인정보 수집 동의' },
      { elementNo: 6, kind: '버튼', label: '신청하기' },
      { elementNo: 7, kind: '링크', label: '신청 내역' },
    ],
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

  assert.deepEqual(await page.click(6, APPROVED), DONE);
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
  assertFailed(await page.input(1, '1234'), 'SCREEN_CHANGED');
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

test('화면은 그대로인데 없는 번호이거나 명령과 맞지 않는 항목이면 ELEMENT_NOT_FOUND', async () => {
  const page = open(FORM);
  await page.read();
  const send = (type, elementNo) => page.send({ type, elementNo, value: '값', screenCommandId: 1 });
  assertFailed(await send('CLICK', 99), 'ELEMENT_NOT_FOUND');
  assertFailed(await send('CLICK', 1), 'ELEMENT_NOT_FOUND');
  assertFailed(await send('INPUT', 6), 'ELEMENT_NOT_FOUND');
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
  // 글에 번호가 남은 항목만 목록에 담음
  const lastNo = Number(screen.text.match(/\[(\d+)\][^\n]*$/)[1]);
  assert.equal(screen.items.length, lastNo);
  assert.equal(screen.items.at(-1).elementNo, lastNo);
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
  assertFailed(await page.input(1, '1234'), 'SCREEN_CHANGED');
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
      assert.deepEqual(result.screen.items, expected.screen.items);
      assert.deepEqual(result.screen.submissionTargets, expected.screen.submissionTargets);
    }
  }
  assert.deepEqual(page.submitted, [{ name: '김민수', date: '1월 10일' }]);
});

test('폼의 이름과 폼 앞의 제목이 모두 없으면 제출 대상으로 알려 주지 않는다', async () => {
  const { screen } = await open('<form action="/apply"><h2>폼 안의 제목</h2><button>보내기</button></form>').read();
  assert.deepEqual(screen.submissionTargets, []);
  assert.match(screen.text, /\[1\] 보내기 버튼$/);
});

test('입력할 칸의 이름이 명령과 다르면 입력하지 않는다', async () => {
  const page = open(FORM);
  await page.read();
  const command = { type: 'INPUT', screenCommandId: 1, elementNo: 1, value: '김민수' };
  assertFailed(await page.send({ ...command, label: '이메일' }), 'SCREEN_CHANGED');
  assertFailed(await page.send({ ...command, label: null }), 'SCREEN_CHANGED');
  // 읽은 뒤 페이지가 이름을 바꾼 경우
  page.document.querySelector('label').textContent = '보호자 이름';
  assertFailed(await page.send({ ...command, label: '이름' }), 'SCREEN_CHANGED');
  assert.equal(page.document.getElementById('name').value, '');
});

// ───── 제출 직전 비교 ─────

test('번호, 이름, 값 중 하나라도 승인한 것과 다르면 제출하지 않는다', async () => {
  const change = (index, patch) =>
    APPROVED.map((expected, i) => (i === index ? { ...expected, ...patch } : expected));
  const cases = {
    '값이 다름': change(0, { value: '김민지' }),
    '이름이 다름': change(0, { label: '보호자 이름' }),
    '번호가 다름': change(0, { elementNo: 2 }),
    '없는 번호': change(0, { elementNo: 99 }),
    '입력칸이 아닌 번호': change(0, { elementNo: 6, label: '신청하기' }),
    '고른 값이 다름': change(3, { value: '오프라인' }),
    '체크 상태가 다름': change(4, { value: '선택 안 함' }),
    '값이 없음': change(0, { value: null }),
    '승인에서 빠진 칸에 값이 있음': APPROVED.slice(1),
    '승인한 값이 비어 있음': [],
    '승인한 값이 오지 않음': null,
  };
  const page = await openFilled();
  for (const [name, expectedValues] of Object.entries(cases)) {
    await page.read();
    assertFailed(await page.click(6, expectedValues), 'VALUE_MISMATCH', name);
  }
  assert.deepEqual(page.submitted, []);

  await page.read();
  assert.deepEqual(await page.click(6, APPROVED), DONE);
  assert.equal(page.submitted.length, 1);
});

test('화면을 읽은 뒤 페이지가 값이나 이름을 바꾸면 제출하지 않는다', async () => {
  const page = await openFilled();
  const name = page.document.getElementById('name');
  name.value = '다른 사람';
  assertFailed(await page.click(6, APPROVED), 'VALUE_MISMATCH');

  name.value = '김민수';
  await page.read();
  page.document.querySelector('label').textContent = '보호자 이름';
  assertFailed(await page.click(6, APPROVED), 'SCREEN_CHANGED');
  await page.read();
  assertFailed(await page.click(6, APPROVED), 'VALUE_MISMATCH');
  assert.deepEqual(page.submitted, []);
});

test('승인하지 않은 칸에 값이 있으면 제출하지 않는다', async () => {
  const extras = [
    '<label><input type="checkbox" name="marketing" checked> 마케팅 수신 동의</label>',
    '<input type="checkbox" name="hidden" checked style="display:none">',
    '<input type="radio" name="plan" value="유료" checked>',
    '<select name="amount"><option>1만원</option></select>',
    '<textarea name="memo">미리 적힌 글</textarea>',
    '<input name="pw" type="password" value="secret">',
  ];
  const check = async (extra) => {
    const page = await openFilled(extra);
    const { screen } = await page.read();
    const submit = Number(screen.text.match(/\[(\d+)\] 신청하기 버튼/)[1]);
    assertFailed(await page.click(submit, APPROVED), 'VALUE_MISMATCH', extra);
    assert.deepEqual(page.submitted, [], extra);
  };
  await Promise.all(extras.map(check));
});

test('비어 있는 칸, 제출되지 않는 칸, 다른 폼의 칸은 제출을 막지 않는다', async () => {
  const page = await openFilled(`
    <input type="hidden" name="token" value="t"><input name="old" value="지난 값" disabled>
    <input type="checkbox" name="marketing" style="display:none">
    <select name="job" style="display:none"><option value="">골라 주세요</option><option>개발자</option></select>`);
  page.document.body.insertAdjacentHTML('beforeend', '<form><input name="q" value="검색어"></form>');
  await page.read();
  assert.deepEqual(await page.click(6, APPROVED), DONE);
  assert.equal(page.submitted.length, 1);
});

test('form 없이 만든 페이지도 승인한 값이 오면 모든 칸을 비교한다', async () => {
  const page = open(`
    <input aria-label="제목" value="안녕하세요"><input aria-label="태그" value="공지">
    <div role="button">올리기</div>`);
  let clicked = 0;
  page.document.querySelector('div').addEventListener('click', () => clicked++);
  const title = { elementNo: 1, label: '제목', value: '안녕하세요' };
  await page.read();
  assertFailed(await page.click(3, [title]), 'VALUE_MISMATCH');
  await page.read();
  const tag = { elementNo: 2, label: '태그', value: '공지' };
  assert.deepEqual(await page.click(3, [title, tag]), DONE);
  assert.equal(clicked, 1);
});

test('글자가 같은 선택지가 미리 골라져 있으면 제출하지 않는다', async () => {
  const page = open(`<h1>예약</h1><form>
    <select aria-label="시간"><option value="1">오전</option><option value="2">오전</option></select>
    <button>예약하기</button></form>`);
  await page.read();
  const time = { elementNo: 1, label: '시간', value: '오전' };
  assertFailed(await page.click(2, [time]), 'VALUE_MISMATCH');
  assert.deepEqual(page.submitted, []);
});

test('제출하지 않는 버튼과 링크는 입력한 값이 있어도 누를 수 있다', async () => {
  const page = await openFilled('<button type="button">주소 찾기</button>');
  await page.read();
  assert.deepEqual(await page.click(6), DONE);
  assert.deepEqual(page.submitted, []);
});

// ───── 읽은 뒤 바뀐 화면 ─────

test('읽은 뒤 주소, 항목, 제출 대상이 바뀌면 입력하거나 누르지 않는다', async () => {
  const cases = {
    '주소': ({ window }) => window.history.pushState(null, '', '/apply?step=2'),
    '주소의 # 뒤': ({ window }) => window.history.replaceState(null, '', '#two'),
    '항목이 늘어남': ({ document }) => document.body.insertAdjacentHTML('beforeend', '<button>닫기</button>'),
    '항목이 사라짐': ({ document }) => document.querySelector('a').remove(),
    '항목이 숨겨짐': ({ document }) => (document.querySelector('a').style.display = 'none'),
    '항목을 사용할 수 없게 됨': ({ document }) => (document.querySelector('button').disabled = true),
    '이름': ({ document }) => (document.querySelector('a').textContent = '내 신청'),
    '종류': ({ document }) => document.querySelector('a').setAttribute('onclick', ''),
    '순서': ({ document }) => document.body.prepend(document.querySelector('a')),
    '전송 주소': ({ document }) => document.querySelector('form').setAttribute('action', '/other'),
    '전송 방식': ({ document }) => document.querySelector('form').setAttribute('method', 'get'),
    '대상 이름': ({ document }) => (document.querySelector('h1').textContent = '다른 모임 신청'),
    '대상을 알 수 없게 됨': ({ document }) => document.querySelector('h1').remove(),
  };
  const check = async ([name, change]) => {
    const page = await openFilled();
    const { screen } = await page.read();
    change(page);
    assertFailed(await page.send({ type: 'INPUT', screenCommandId: 7, elementNo: 1, value: '김민지' }), 'SCREEN_CHANGED', name);
    assertFailed(await page.send({ type: 'CLICK', screenCommandId: 7, elementNo: 6, expectedValues: APPROVED }), 'SCREEN_CHANGED', name);
    assert.equal(page.document.getElementById('name').value, '김민수', name);
    assert.deepEqual(page.submitted, [], name);
    assert.equal(screen.items.length, 7);
  };
  await Promise.all(Object.entries(cases).map(check));
});

test('이름이 같은 항목끼리 자리를 바꾸면 누르지 않는다', async () => {
  const page = open('<ul><li>첫 글 <button>삭제</button></li><li>둘째 글 <button>삭제</button></li></ul>');
  let clicked = 0;
  page.document.addEventListener('click', () => clicked++);
  await page.read();
  page.document.querySelector('ul').append(page.document.querySelector('li'));
  assertFailed(await page.click(1), 'SCREEN_CHANGED');
  assert.equal(clicked, 0);
});

test('값이나 글만 바뀐 것은 화면이 바뀐 것으로 보지 않는다', async () => {
  const page = open(`${FORM}<p>남은 자리 3</p>`);
  await page.read();
  page.document.getElementById('track').value = 'fe';
  page.document.querySelector('p').textContent = '남은 자리 2';
  assert.equal((await page.input(1, '김민수')).status, 'DONE');
});

test('제출 버튼은 승인한 제출 대상과 같을 때만 누른다', async () => {
  const target = { actionUrl: 'https://example.com/apply', method: 'POST', contextLabel: '모임 신청' };
  const page = await openFilled();
  await page.read();
  const click = (expectedTarget) =>
    page.send({ type: 'CLICK', screenCommandId: 7, elementNo: 6, expectedValues: APPROVED, expectedTarget });
  const wrong = [
    null,
    undefined,
    {},
    { ...target, actionUrl: 'https://example.com/other' },
    { ...target, method: 'GET' },
    { ...target, contextLabel: '다른 모임' },
  ];
  for (const expectedTarget of wrong) {
    assertFailed(await click(expectedTarget), 'SCREEN_CHANGED', JSON.stringify(expectedTarget));
  }
  assert.deepEqual(page.submitted, []);
  assert.deepEqual(await click(target), DONE);
  assert.equal(page.submitted.length, 1);
});

test('제출 대상을 확인할 수 없는 버튼은 승인한 대상이 와도 누르지 않는다', async () => {
  const page = open(`<form action="/apply"><button>보내기</button></form><button>바깥</button>`);
  let clicked = 0;
  page.document.addEventListener('click', () => clicked++);
  await page.read();
  const expectedTarget = { actionUrl: 'https://example.com/apply', method: 'GET', contextLabel: '' };
  const send = (elementNo, target) =>
    page.send({ type: 'CLICK', screenCommandId: 1, elementNo, expectedTarget: target });
  assertFailed(await send(1, null), 'SCREEN_CHANGED');
  assertFailed(await send(1, expectedTarget), 'SCREEN_CHANGED');
  assertFailed(await send(2, expectedTarget), 'SCREEN_CHANGED');
  assert.equal(clicked, 0);
  assert.deepEqual(await send(2, null), DONE);
});

test('글이 잘려 번호가 보이지 않은 항목은 누르지 않는다', async () => {
  const page = open(`<button>처음</button><p>${'가'.repeat(19_990)}</p><button>마지막</button>`);
  let clicked = 0;
  page.document.addEventListener('click', () => clicked++);
  const { screen } = await page.read();
  assert.equal(screen.truncated, true);
  assert.equal(screen.items.length, 1);
  assertFailed(await page.click(2), 'ELEMENT_NOT_FOUND');
  assert.equal(clicked, 0);
});

test('브라우저가 받지 않는 값이면 원래 값을 그대로 두고 페이지에도 알리지 않는다', async () => {
  const page = open('<input aria-label="날짜" type="date" value="2027-01-10">');
  const input = page.document.querySelector('input');
  let changed = 0;
  input.addEventListener('input', () => changed++);
  input.addEventListener('change', () => changed++);
  await page.read();
  assertFailed(await page.input(1, '1월 11일'), 'VALUE_MISMATCH');
  assert.equal(input.value, '2027-01-10');
  assert.equal(changed, 0);
});

test('예상하지 못한 오류는 읽기면 PAGE_LOAD_FAILED, 쓰기면 RESULT_UNKNOWN', async () => {
  const page = open('<button>누르기</button><a href="/list">목록</a>');
  await page.read();
  const fail = () => {
    throw new Error('페이지 오류');
  };
  page.document.querySelector('button').click = fail;
  page.document.querySelector('a').click = fail;
  const failed = (errorCode) => ({ status: 'FAILED', errorCode, screen: null });
  const click = { type: 'CLICK', screenCommandId: 1, elementNo: 1 };
  assert.deepEqual(await page.send(click), failed('RESULT_UNKNOWN'));
  assert.deepEqual(await page.send({ ...click, isWrite: undefined }), failed('RESULT_UNKNOWN'));
  assert.deepEqual(await page.send({ ...click, elementNo: 2, isWrite: false }), failed('PAGE_LOAD_FAILED'));
  page.document.body.remove();
  assert.deepEqual(await page.read(), failed('PAGE_LOAD_FAILED'));
});

test('입력과 제출은 isWrite가 false로 잘못 와도 RESULT_UNKNOWN', async () => {
  const unknown = { status: 'FAILED', errorCode: 'RESULT_UNKNOWN', screen: null };
  const fail = () => {
    throw new Error('페이지 오류');
  };
  const page = await openFilled();
  await page.read();
  page.document.querySelector('button').click = fail;
  page.document.getElementById('name').focus = fail;
  const command = { isWrite: false, screenCommandId: 7 };
  const submit = { ...command, type: 'CLICK', elementNo: 6, expectedValues: APPROVED };
  assert.deepEqual(await page.send(submit), unknown);
  assert.deepEqual(await page.send({ ...command, type: 'INPUT', elementNo: 1, value: '김민지' }), unknown);
});

test('읽기로 표시된 CLICK은 링크만 누른다', async () => {
  const page = open(`
    <button>예약</button><button type="button">좋아요</button><div role="button">접기</div>
    <a href="#" onclick="">삭제</a><a href="/list">목록</a>
    <h1>신청</h1><form><button>신청하기</button></form>`);
  const clicked = [];
  page.document.addEventListener('click', (event) => {
    event.preventDefault();
    clicked.push(event.target.textContent);
  });
  await page.read();
  const send = (elementNo, isWrite) =>
    page.send({ type: 'CLICK', screenCommandId: 1, elementNo, isWrite, expectedTarget: null, expectedValues: null });
  for (const elementNo of [1, 2, 3, 4]) {
    assertFailed(await send(elementNo, false), 'ELEMENT_NOT_FOUND', String(elementNo));
  }
  // 제출 버튼은 제출 대상이 없는 것이 먼저임
  assertFailed(await send(6, false), 'SCREEN_CHANGED');
  assert.deepEqual(clicked, []);
  assert.deepEqual(await send(5, false), DONE);
  assert.deepEqual(await send(1, true), DONE);
  assert.deepEqual(clicked, ['목록', '예약']);
});
