import assert from 'node:assert/strict';
import { after, before, test } from 'node:test';
import { createPracticeServer } from './server.mjs';

const server = createPracticeServer();
let baseUrl;

before(async () => {
  await new Promise((resolve) => server.listen(0, '127.0.0.1', resolve));
  baseUrl = `http://127.0.0.1:${server.address().port}`;
});

after(() => server.close());

const VALID = {
  name: '김민수',
  email: 'minsu@example.com',
  track: '백엔드',
  mode: '온라인',
  motivation: '',
  privacy: 'on',
};

const submit = (form) =>
  fetch(`${baseUrl}/meetup/apply`, { method: 'POST', body: new URLSearchParams(form) });

test('신청서 페이지가 열린다', async () => {
  const response = await fetch(`${baseUrl}/`);
  assert.equal(response.status, 200);
  assert.match(await response.text(), /<h1>백엔드 모임 신청<\/h1>/);
});

test('제출하면 결과 주소로 이동하고 다시 열어도 같은 결과가 보인다', async () => {
  const submitted = await submit(VALID);
  assert.equal(submitted.status, 200);
  assert.match(submitted.url, /\/meetup\/applications\/\d+$/);

  const reopened = await (await fetch(submitted.url)).text();
  assert.equal(reopened, await submitted.text());
  assert.match(reopened, /김민수/);
  assert.match(reopened, /마케팅 수신 동의<\/dt><dd>동의 안 함/);
});

test('필수 항목이 빠지면 저장하지 않고 입력한 값을 남겨 둔다', async () => {
  const { privacy, ...withoutConsent } = VALID;
  const response = await submit({ ...withoutConsent, name: '저장안됨' });
  const body = await response.text();
  assert.equal(response.status, 400);
  assert.match(body, /개인정보 수집에 동의해 주세요/);
  assert.match(body, /value="저장안됨"/);

  const list = await (await fetch(`${baseUrl}/meetup/applications`)).text();
  assert.doesNotMatch(list, /저장안됨/);
});

test('입력한 HTML은 실행되지 않고 글자로 보인다', async () => {
  const response = await submit({ ...VALID, name: '<script>alert(1)</script>' });
  const body = await response.text();
  assert.doesNotMatch(body, /<script>/);
  assert.match(body, /&lt;script&gt;/);
});

test('없는 신청 번호는 404', async () => {
  assert.equal((await fetch(`${baseUrl}/meetup/applications/0`)).status, 404);
  assert.equal((await fetch(`${baseUrl}/meetup/applications/999`)).status, 404);
});

const post = (path, form, cookie = '') =>
  fetch(`${baseUrl}${path}`, {
    method: 'POST', body: new URLSearchParams(form), headers: { cookie }, redirect: 'manual',
  });
const get = (path, cookie = '') => fetch(`${baseUrl}${path}`, { headers: { cookie }, redirect: 'manual' });
const ACCOUNT = { id: 'hedge', password: 'practice1234' };

async function login() {
  const response = await post('/board/login', ACCOUNT);
  assert.equal(response.headers.get('location'), '/board/write');
  return response.headers.get('set-cookie').split(';')[0];
}

test('게시판은 로그인해야 글을 쓸 수 있다', async () => {
  const written = { title: '로그인 없이 쓴 글', content: '내용' };
  for (const cookie of ['', 'practice_board=', 'practice_board=guess']) {
    assert.equal((await get('/board/write', cookie)).headers.get('location'), '/board/login');
    assert.equal((await post('/board/write', written, cookie)).headers.get('location'), '/board/login');
  }
  assert.doesNotMatch(await (await get('/board/posts')).text(), /로그인 없이 쓴 글/);
});

test('계정이 틀리면 로그인되지 않고, 비밀번호를 화면에 다시 보여 주지 않는다', async () => {
  const response = await post('/board/login', { id: 'hedge', password: 'wrong-password' });
  assert.equal(response.status, 400);
  assert.equal(response.headers.get('set-cookie'), null);
  const body = await response.text();
  assert.match(body, /맞지 않습니다/);
  assert.doesNotMatch(body, /wrong-password|practice1234/);
});

test('글을 쓰면 결과 주소로 이동하고, 다시 열어도 목록에서도 보인다', async () => {
  const cookie = await login();
  const response = await post('/board/write', { title: '<b>1월 모임</b>', content: '첫 줄\n둘째 줄' }, cookie);
  const location = response.headers.get('location');
  assert.match(location, /^\/board\/posts\/[1-9]\d*$/);
  const body = await (await get(location)).text();
  assert.match(body, /<title>글이 등록되었습니다<\/title>/);
  assert.match(body, /&lt;b&gt;1월 모임&lt;\/b&gt;/);
  assert.match(body, /첫 줄\n둘째 줄/);
  assert.match(await (await get('/board/posts')).text(), new RegExp(`href="${location}"`));
});

test('제목이나 내용이 없으면 글을 저장하지 않고 입력한 값을 남겨 둔다', async () => {
  const cookie = await login();
  const response = await post('/board/write', { title: '내용 없는 글', content: ' ' }, cookie);
  assert.equal(response.status, 400);
  assert.match(await response.text(), /value="내용 없는 글"/);
  assert.doesNotMatch(await (await get('/board/posts')).text(), /내용 없는 글/);
});

test('로그아웃하면 전에 쓰던 쿠키로도 글을 쓸 수 없다', async () => {
  const cookie = await login();
  assert.equal((await get('/board/write', cookie)).status, 200);
  await post('/board/logout', {}, cookie);
  assert.equal((await get('/board/write', cookie)).headers.get('location'), '/board/login');
});

const bookableDates = async () =>
  Array.from((await (await get('/room/reserve')).text()).matchAll(/<option value="(.+?)">(.+?)</g), ([, value, text]) => ({ value, text }));

test('예약하면 결과 주소로 이동하고, 다시 열어도 목록에서도 보인다', async () => {
  const dates = await bookableDates();
  assert.equal(new Set(dates.map(({ value }) => value)).size, 14);
  const date = dates[3];
  const location = (await post('/room/reserve', { date: date.value, time: '14:00' })).headers.get('location');
  assert.match(location, /^\/room\/reservations\/[1-9]\d*$/);
  const body = await (await get(location)).text();
  assert.match(body, /<title>예약이 완료되었습니다<\/title>/);
  assert.ok(body.includes(`<dd>${date.text}</dd>`));
  assert.ok(body.includes('<dd>14:00</dd>'));
  const list = await (await get('/room/reservations')).text();
  assert.ok(list.includes(`href="${location}"`) && list.includes(`${date.text} 14:00`));
});

test('날짜나 시간을 고르지 않았거나 없는 값이면 예약하지 않는다', async () => {
  const before = await (await get('/room/reservations')).text();
  const [{ value: date }] = await bookableDates();
  const forms = [{}, { date }, { time: '14:00' }, { date, time: '03:00' }, { date: '2020-01-01', time: '14:00' }];
  for (const form of forms) {
    assert.equal((await post('/room/reserve', form)).status, 400, JSON.stringify(form));
  }
  assert.equal(await (await get('/room/reservations')).text(), before);
});

test('없는 글 번호와 예약 번호는 404', async () => {
  for (const path of ['/board/posts/0', '/board/posts/999', '/room/reservations/0', '/room/reservations/999']) {
    assert.equal((await get(path)).status, 404, path);
  }
});
