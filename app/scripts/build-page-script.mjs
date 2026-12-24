// page-runtime.js를 앱에 넣을 수 있는 문자열로 바꿈
// 앱의 JS 엔진(Hermes)에서는 함수를 문자열로 바꿔도 원래 코드가 나오지 않아 미리 만들어 둠
import { readFile, writeFile } from 'node:fs/promises';
import { fileURLToPath } from 'node:url';

export const SOURCE = new URL('../src/browser/page-runtime.js', import.meta.url);
export const OUTPUT = new URL('../src/browser/page-runtime.generated.ts', import.meta.url);

export function render(source) {
  const code = source.replace(/\r\n/g, '\n');
  return `// npm run build:page-script로 만든 파일. 직접 고치지 않고 page-runtime.js를 고침
export const PAGE_RUNTIME = ${JSON.stringify(code)};
`;
}

if (process.argv[1] === fileURLToPath(import.meta.url)) {
  await writeFile(OUTPUT, render(await readFile(SOURCE, 'utf8')));
}
