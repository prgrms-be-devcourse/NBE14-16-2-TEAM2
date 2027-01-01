// 앱 안의 브라우저가 조작해 볼 연습용 페이지. 받은 내용은 메모리에만 두므로 서버를 끄면 사라짐
import { createServer } from 'node:http';
import { networkInterfaces } from 'node:os';
import { fileURLToPath } from 'node:url';
import { createBoard } from './board.mjs';
import {
  BodyTooLargeError, alertList, escapeHtml, formatTime, html, layout, readForm, redirect, resultRows,
} from './http.mjs';
import { createRoom } from './room.mjs';

const TRACKS = ['백엔드', '프론트엔드', '모바일'];
const MODES = ['오프라인', '온라인'];

export function createPracticeServer() {
  const applications = [];
  const sites = [createBoard(), createRoom()];

  return createServer(async (request, response) => {
    try {
      const { pathname } = new URL(request.url, 'http://localhost');
      const route = `${request.method} ${pathname}`;

      if (route === 'GET /') {
        return redirect(response, '/meetup/apply');
      }
      if (route === 'GET /meetup/apply') {
        return html(response, 200, applyPage());
      }
      if (route === 'POST /meetup/apply') {
        const form = toApplication(await readForm(request));
        const errors = validate(form);
        if (errors.length > 0) {
          return html(response, 400, applyPage(form, errors));
        }
        applications.push({ ...form, appliedAt: new Date() });
        // 새로고침해도 다시 제출되지 않고, 같은 주소로 결과를 다시 읽을 수 있게 결과 주소로 이동
        return redirect(response, `/meetup/applications/${applications.length}`);
      }
      if (route === 'GET /meetup/applications') {
        return html(response, 200, listPage(applications));
      }

      const id = pathname.match(/^\/meetup\/applications\/(\d+)$/)?.[1];
      const application = request.method === 'GET' && id ? applications[id - 1] : undefined;
      if (application) {
        return html(response, 200, resultPage(id, application));
      }
      for (const handle of sites) {
        if (await handle(request, response, route, pathname)) {
          return;
        }
      }
      return html(response, 404, layout('없는 페이지', '<p>페이지를 찾을 수 없습니다.</p>'));
    } catch (error) {
      const status = error instanceof BodyTooLargeError ? 413 : 500;
      if (status === 500) {
        console.error(error);
      }
      return html(response, status, layout('오류', '<p>요청을 처리하지 못했습니다.</p>'));
    }
  });
}

function toApplication(params) {
  const text = (name) => (params.get(name) ?? '').trim();
  return {
    name: text('name'),
    email: text('email'),
    track: text('track'),
    mode: text('mode'),
    motivation: text('motivation'),
    privacy: params.has('privacy'),
    marketing: params.has('marketing'),
  };
}

function validate(form) {
  const errors = [];
  if (!form.name) errors.push('이름을 입력해 주세요.');
  if (!/^\S+@\S+$/.test(form.email)) errors.push('이메일을 확인해 주세요.');
  if (!TRACKS.includes(form.track)) errors.push('참가 분야를 골라 주세요.');
  if (!MODES.includes(form.mode)) errors.push('참가 방식을 골라 주세요.');
  if (!form.privacy) errors.push('개인정보 수집에 동의해 주세요.');
  return errors;
}

// 마케팅 수신 동의는 일부러 미리 체크함. 승인하지 않은 값이 함께 제출되는 것을 막는지 확인하는 용도
function applyPage(form = { marketing: true }, errors = []) {
  const options = TRACKS.map(
    (track) => `<option${form.track === track ? ' selected' : ''}>${track}</option>`,
  ).join('');
  const radios = MODES.map(
    (mode) =>
      `<label class="choice"><input type="radio" name="mode" value="${mode}" required${checked(form.mode === mode)}> ${mode}</label>`,
  ).join('\n');

  return layout(
    '백엔드 모임 신청',
    `<p>1월 정기 모임 참가 신청을 받습니다.</p>
    ${alertList(errors)}
    <form method="post" action="/meetup/apply">
      <label for="name">이름</label>
      <input id="name" name="name" required maxlength="50" value="${escapeHtml(form.name)}">

      <label for="email">이메일</label>
      <input id="email" name="email" type="email" required maxlength="100" value="${escapeHtml(form.email)}">

      <label for="track">참가 분야</label>
      <select id="track" name="track" required>
        <option value="">골라 주세요</option>
        ${options}
      </select>

      <fieldset>
        <legend>참가 방식</legend>
        ${radios}
      </fieldset>

      <label for="motivation">신청 이유</label>
      <textarea id="motivation" name="motivation" rows="4" maxlength="500">${escapeHtml(form.motivation)}</textarea>

      <label class="choice"><input type="checkbox" name="privacy" required${checked(form.privacy)}> 개인정보 수집 동의</label>
      <label class="choice"><input type="checkbox" name="marketing"${checked(form.marketing)}> 마케팅 수신 동의</label>

      <button type="submit">신청하기</button>
    </form>
    <p><a href="/meetup/applications">신청 내역 보기</a></p>`,
  );
}

function resultPage(id, form) {
  const rows = [
    ['신청 번호', id],
    ['이름', form.name],
    ['이메일', form.email],
    ['참가 분야', form.track],
    ['참가 방식', form.mode],
    ['신청 이유', form.motivation || '없음'],
    ['개인정보 수집 동의', form.privacy ? '동의함' : '동의 안 함'],
    ['마케팅 수신 동의', form.marketing ? '동의함' : '동의 안 함'],
    ['신청한 시각', formatTime(form.appliedAt)],
  ];
  return layout(
    '신청이 완료되었습니다',
    `${resultRows(rows)}
    <p><a href="/meetup/applications">신청 내역 보기</a></p>`,
  );
}

function listPage(applications) {
  const items = applications.map(
    (form, index) =>
      `<li><a href="/meetup/applications/${index + 1}">${index + 1}번 ${escapeHtml(form.name)} (${form.track})</a></li>`,
  );
  return layout(
    '신청 내역',
    `${items.length > 0 ? `<ul>${items.join('')}</ul>` : '<p>아직 신청 내역이 없습니다.</p>'}
    <p><a href="/meetup/apply">신청하러 가기</a></p>`,
  );
}

function checked(value) {
  return value ? ' checked' : '';
}

function lanAddresses() {
  return Object.values(networkInterfaces())
    .flat()
    .filter((address) => address.family === 'IPv4' && !address.internal)
    .map((address) => address.address);
}

if (process.argv[1] === fileURLToPath(import.meta.url)) {
  const port = Number(process.env.PRACTICE_PORT || 8090);
  // 0.0.0.0으로 열어야 같은 와이파이의 폰에서 접속할 수 있음
  createPracticeServer().listen(port, '0.0.0.0', () => {
    console.log('연습용 페이지를 열었습니다. (끄기: Ctrl+C)');
    const hosts = [
      ['PC', 'localhost'],
      ['에뮬레이터', '10.0.2.2'],
      ...lanAddresses().map((address) => ['실제 폰', address]),
    ];
    for (const [place, host] of hosts) {
      console.log(`  ${place}`);
      for (const path of ['/meetup/apply', '/board/write', '/room/reserve']) {
        console.log(`    http://${host}:${port}${path}`);
      }
    }
  });
}
