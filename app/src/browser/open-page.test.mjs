import assert from 'node:assert/strict';
import { test } from 'node:test';
import { loadTs } from '../../scripts/load-ts.mjs';

const { findHandoffUrl, findLeftUrl, isPageOf, NO_PAGES, openNext } = await loadTs(
  new URL('./open-page.ts', import.meta.url),
);

const URL_A = 'http://localhost:8090/a';
const LOGIN_A = 'http://localhost:8090/a/login';
const URL_B = 'http://localhost:8090/b';

test('응답이 없던 주소를 다시 열어도 새 번호를 줌', () => {
  const first = openNext(NO_PAGES, 1, URL_A, '');
  const second = openNext(first, 1, URL_A, URL_A);
  assert.notEqual(second.current.id, first.current.id);
  assert.equal(second.current.url, first.current.url);
});

test('다른 작업이 페이지를 열면 앞 작업의 페이지로 보지 않음', () => {
  assert.equal(isPageOf(NO_PAGES, 1), false);
  const first = openNext(NO_PAGES, 1, URL_A, '');
  assert.equal(isPageOf(first, 1), true);
  const second = openNext(first, 2, URL_B, LOGIN_A);
  assert.equal(isPageOf(second, 1), false);
  assert.equal(isPageOf(second, 2), true);
});

test('다른 작업이 바꾼 페이지는 바뀌기 전에 있던 주소로 다시 열 수 있음', () => {
  const first = openNext(NO_PAGES, 1, URL_A, '');
  assert.equal(findLeftUrl(first, 1), null); // 아직 열려 있음
  const second = openNext(first, 2, URL_B, LOGIN_A);
  assert.equal(findLeftUrl(second, 1), LOGIN_A); // 처음 연 주소가 아니라 이동한 뒤의 주소
  assert.equal(findLeftUrl(second, 3), null); // 연 적이 없음

  const reopened = openNext(second, 1, LOGIN_A, URL_B);
  assert.equal(isPageOf(reopened, 1), true);
  assert.equal(findLeftUrl(reopened, 1), null);
  assert.equal(findLeftUrl(reopened, 2), URL_B);
});

test('직접 하기 카드의 페이지가 닫혔으면 보던 주소를, 모르면 카드의 사이트를 엶', () => {
  const site = 'http://localhost:8090';
  assert.equal(findHandoffUrl(NO_PAGES, 1, site), site);
  const opened = openNext(NO_PAGES, 1, URL_A, '');
  assert.equal(findHandoffUrl(opened, 1, site), null);
  const taken = openNext(opened, 2, URL_B, LOGIN_A);
  assert.equal(findHandoffUrl(taken, 1, site), LOGIN_A);
});
