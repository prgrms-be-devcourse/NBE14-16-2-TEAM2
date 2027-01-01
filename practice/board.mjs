// 연습용 게시판. 로그인해야 글을 쓸 수 있음
import { randomUUID } from 'node:crypto';
import { alertList, escapeHtml, formatTime, html, layout, readForm, redirect, resultRows } from './http.mjs';

// 누구나 아는 연습용 계정. 실제 비밀번호를 넣지 않도록 정해 둔 계정만 받음
const ACCOUNT = { id: 'hedge', password: 'practice1234' };
const SESSION_COOKIE = 'practice_board';

// 처리한 요청이면 true를 반환
export function createBoard() {
  const posts = [];
  const sessions = new Set();

  return async function handle(request, response, route, pathname) {
    const session = readCookie(request, SESSION_COOKIE);
    const isLoggedIn = sessions.has(session);

    switch (route) {
      case 'GET /board/login':
        if (isLoggedIn) {
          redirect(response, '/board/write');
        } else {
          html(response, 200, loginPage());
        }
        return true;
      case 'POST /board/login': {
        const params = await readForm(request);
        const id = (params.get('id') ?? '').trim();
        if (id !== ACCOUNT.id || params.get('password') !== ACCOUNT.password) {
          html(response, 400, loginPage(id, ['아이디 또는 비밀번호가 맞지 않습니다.']));
          return true;
        }
        const created = randomUUID();
        sessions.add(created);
        redirect(response, '/board/write', { 'Set-Cookie': sessionCookie(created) });
        return true;
      }
      case 'POST /board/logout':
        sessions.delete(session);
        redirect(response, '/board/login', { 'Set-Cookie': `${sessionCookie('')}; Max-Age=0` });
        return true;
      case 'GET /board/write':
        if (isLoggedIn) {
          html(response, 200, writePage());
        } else {
          redirect(response, '/board/login');
        }
        return true;
      case 'POST /board/write': {
        if (!isLoggedIn) {
          redirect(response, '/board/login');
          return true;
        }
        const params = await readForm(request);
        const post = {
          title: (params.get('title') ?? '').trim(),
          content: (params.get('content') ?? '').trim(),
        };
        const errors = [];
        if (!post.title) errors.push('제목을 입력해 주세요.');
        if (!post.content) errors.push('내용을 입력해 주세요.');
        if (errors.length > 0) {
          html(response, 400, writePage(post, errors));
          return true;
        }
        posts.push({ ...post, author: ACCOUNT.id, writtenAt: new Date() });
        redirect(response, `/board/posts/${posts.length}`);
        return true;
      }
      case 'GET /board/posts':
        html(response, 200, listPage(posts, isLoggedIn));
        return true;
    }

    const no = pathname.match(/^\/board\/posts\/([1-9]\d*)$/)?.[1];
    const post = request.method === 'GET' && no ? posts[no - 1] : undefined;
    if (post) {
      html(response, 200, postPage(no, post));
      return true;
    }
    return false;
  };
}

function readCookie(request, name) {
  const cookies = (request.headers.cookie ?? '').split(';').map((cookie) => cookie.trim());
  return cookies.find((cookie) => cookie.startsWith(`${name}=`))?.slice(name.length + 1);
}

function sessionCookie(value) {
  return `${SESSION_COOKIE}=${value}; Path=/board; HttpOnly; SameSite=Lax`;
}

// 비밀번호는 화면에 적지 않음. 화면의 글은 모델에 전달됨
function loginPage(id = '', errors = []) {
  return layout(
    '게시판 로그인',
    `<p>글을 쓰려면 로그인해 주세요. 실제로 쓰는 비밀번호는 넣지 마세요.</p>
    ${alertList(errors)}
    <form method="post" action="/board/login">
      <label for="id">아이디</label>
      <input id="id" name="id" required maxlength="50" autocomplete="username" autocapitalize="none" value="${escapeHtml(id)}">

      <label for="password">비밀번호</label>
      <input id="password" name="password" type="password" required maxlength="50" autocomplete="current-password">

      <button type="submit">로그인</button>
    </form>
    <p><a href="/board/posts">글 목록 보기</a></p>`,
  );
}

function writePage(post = {}, errors = []) {
  return layout(
    '자유 게시판 글쓰기',
    `${alertList(errors)}
    <form method="post" action="/board/write">
      <label for="title">제목</label>
      <input id="title" name="title" required maxlength="100" value="${escapeHtml(post.title)}">

      <label for="content">내용</label>
      <textarea id="content" name="content" rows="8" required maxlength="2000">${escapeHtml(post.content)}</textarea>

      <button type="submit">등록하기</button>
    </form>
    <p><a href="/board/posts">글 목록 보기</a></p>`,
  );
}

function postPage(no, post) {
  return layout(
    '글이 등록되었습니다',
    `${resultRows([
      ['글 번호', no],
      ['제목', post.title],
      ['내용', post.content],
      ['작성자', post.author],
      ['등록한 시각', formatTime(post.writtenAt)],
    ])}
    <p><a href="/board/posts">글 목록 보기</a></p>`,
  );
}

function listPage(posts, isLoggedIn) {
  const items = posts.map(
    (post, index) => `<li><a href="/board/posts/${index + 1}">${index + 1}번 ${escapeHtml(post.title)}</a></li>`,
  );
  return layout(
    '자유 게시판',
    `${items.length > 0 ? `<ul>${items.join('')}</ul>` : '<p>아직 글이 없습니다.</p>'}
    <p><a href="/board/write">글쓰러 가기</a></p>
    ${isLoggedIn ? '<form method="post" action="/board/logout" aria-label="로그아웃"><button type="submit">로그아웃</button></form>' : ''}`,
  );
}
