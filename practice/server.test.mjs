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
