// 연습용 페이지들이 함께 쓰는 요청 읽기, 응답, 화면 틀
const MAX_BODY_BYTES = 100_000;

export class BodyTooLargeError extends Error {}

export async function readForm(request) {
  const chunks = [];
  let size = 0;
  for await (const chunk of request) {
    size += chunk.length;
    if (size > MAX_BODY_BYTES) {
      throw new BodyTooLargeError();
    }
    chunks.push(chunk);
  }
  return new URLSearchParams(Buffer.concat(chunks).toString('utf8'));
}

export function alertList(errors) {
  return errors.length > 0
    ? `<ul role="alert">${errors.map((error) => `<li>${error}</li>`).join('')}</ul>`
    : '';
}

export function resultRows(rows) {
  return `<dl>${rows.map(([key, value]) => `<div><dt>${key}</dt><dd>${escapeHtml(value)}</dd></div>`).join('')}</dl>`;
}

export function formatTime(date) {
  return date.toLocaleString('ko-KR', { timeZone: 'Asia/Seoul' });
}

export function layout(title, content) {
  return `<!doctype html>
<html lang="ko">
<head>
  <meta charset="utf-8">
  <meta name="viewport" content="width=device-width, initial-scale=1">
  <title>${title}</title>
  <style>
    body { max-width: 32rem; margin: 0 auto; padding: 1.5rem; font: 1rem/1.6 system-ui, sans-serif; }
    form { display: grid; gap: 0.5rem; }
    input:not([type=radio], [type=checkbox]), select, textarea, button { width: 100%; box-sizing: border-box; padding: 0.625rem; font: inherit; }
    button { margin-top: 1rem; }
    .choice { display: block; padding: 0.375rem 0; }
    dl > div { display: flex; gap: 1rem; padding: 0.5rem 0; border-bottom: 1px solid #ddd; }
    dt { flex: 0 0 9rem; }
    dd { margin: 0; overflow-wrap: anywhere; white-space: pre-wrap; }
  </style>
</head>
<body>
  <h1>${title}</h1>
  ${content}
</body>
</html>`;
}

export function escapeHtml(value = '') {
  const entities = { '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;' };
  return String(value).replace(/[&<>"']/g, (character) => entities[character]);
}

export function html(response, status, body) {
  response.writeHead(status, { 'Content-Type': 'text/html; charset=utf-8', 'Cache-Control': 'no-store' });
  response.end(body);
}

export function redirect(response, location, headers = {}) {
  response.writeHead(303, { ...headers, Location: location });
  response.end();
}
