// 연습용 회의실 예약. 날짜와 시간을 버튼으로 만들면 누를 때마다 승인이 필요하므로 선택 칸으로 둠
import { alertList, formatTime, html, layout, readForm, redirect, resultRows } from './http.mjs';

const BOOKABLE_DAYS = 14;
const DAY_MS = 24 * 60 * 60 * 1000;
const TIMES = ['10:00', '11:00', '14:00', '15:00', '16:00'];

// 처리한 요청이면 true를 반환
export function createRoom() {
  const reservations = [];

  return async function handle(request, response, route, pathname) {
    switch (route) {
      case 'GET /room/reserve':
        html(response, 200, reservePage());
        return true;
      case 'POST /room/reserve': {
        const params = await readForm(request);
        const form = { date: params.get('date'), time: params.get('time') };
        const errors = [];
        if (!bookableDates().includes(form.date)) errors.push('날짜를 골라 주세요.');
        if (!TIMES.includes(form.time)) errors.push('시간을 골라 주세요.');
        if (errors.length > 0) {
          html(response, 400, reservePage(form, errors));
          return true;
        }
        reservations.push({ ...form, reservedAt: new Date() });
        redirect(response, `/room/reservations/${reservations.length}`);
        return true;
      }
      case 'GET /room/reservations':
        html(response, 200, listPage(reservations));
        return true;
    }

    const no = pathname.match(/^\/room\/reservations\/([1-9]\d*)$/)?.[1];
    const reservation = request.method === 'GET' && no ? reservations[no - 1] : undefined;
    if (reservation) {
      html(response, 200, resultPage(no, reservation));
      return true;
    }
    return false;
  };
}

// 한국 날짜로 내일부터 14일. 예: 2027-01-10
function bookableDates() {
  return Array.from({ length: BOOKABLE_DAYS }, (_, index) =>
    new Date(Date.now() + (index + 1) * DAY_MS).toLocaleDateString('sv-SE', { timeZone: 'Asia/Seoul' }),
  );
}

// 고를 때와 결과에서 같은 글자로 보여 승인한 값과 비교할 수 있게 함. 예: 1월 10일 (일)
function dateText(date) {
  return new Date(`${date}T00:00:00Z`).toLocaleDateString('ko-KR', {
    timeZone: 'UTC', month: 'long', day: 'numeric', weekday: 'short',
  });
}

// 날짜와 시간을 미리 골라 두지 않음. 승인하지 않은 값이 있으면 앱이 제출을 막음
function reservePage(form = {}, errors = []) {
  const options = bookableDates().map(
    (date) => `<option value="${date}"${form.date === date ? ' selected' : ''}>${dateText(date)}</option>`,
  );
  const radios = TIMES.map(
    (time) =>
      `<label class="choice"><input type="radio" name="time" value="${time}" required${form.time === time ? ' checked' : ''}> ${time}</label>`,
  );
  return layout(
    '회의실 예약',
    `<p>한 시간씩 예약할 수 있습니다.</p>
    ${alertList(errors)}
    <form method="post" action="/room/reserve">
      <label for="date">날짜</label>
      <select id="date" name="date" required>
        <option value="">골라 주세요</option>
        ${options.join('')}
      </select>

      <fieldset>
        <legend>시간</legend>
        ${radios.join('\n')}
      </fieldset>

      <button type="submit">예약하기</button>
    </form>
    <p><a href="/room/reservations">예약 내역 보기</a></p>`,
  );
}

function resultPage(no, reservation) {
  return layout(
    '예약이 완료되었습니다',
    `${resultRows([
      ['예약 번호', no],
      ['날짜', dateText(reservation.date)],
      ['시간', reservation.time],
      ['예약한 시각', formatTime(reservation.reservedAt)],
    ])}
    <p><a href="/room/reservations">예약 내역 보기</a></p>`,
  );
}

function listPage(reservations) {
  const items = reservations.map(
    ({ date, time }, index) =>
      `<li><a href="/room/reservations/${index + 1}">${index + 1}번 ${dateText(date)} ${time}</a></li>`,
  );
  return layout(
    '예약 내역',
    `${items.length > 0 ? `<ul>${items.join('')}</ul>` : '<p>아직 예약 내역이 없습니다.</p>'}
    <p><a href="/room/reserve">예약하러 가기</a></p>`,
  );
}
