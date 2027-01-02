import { Buffer } from 'node:buffer';
import { readFile } from 'node:fs/promises';
import ts from 'typescript';

// 테스트에서 TypeScript 파일을 불러옴. 타입 외에는 './'로 시작하는 TypeScript 파일만 import할 수 있음
export async function loadTs(url) {
  return import(await toDataUrl(url));
}

async function toDataUrl(url) {
  const { outputText } = ts.transpileModule(await readFile(url, 'utf8'), {
    compilerOptions: { module: ts.ModuleKind.ESNext, target: ts.ScriptTarget.ES2022 },
  });
  // data: 주소에서는 상대 경로를 찾지 못하므로 import하는 파일도 바꿔 넣음
  let code = outputText;
  for (const [statement, path] of outputText.matchAll(/^import .* from '(\.\/[^']+)';$/gm)) {
    const imported = await toDataUrl(new URL(`${path}.ts`, url));
    code = code.replace(statement, () => statement.replace(path, () => imported));
  }
  return `data:text/javascript;base64,${Buffer.from(code).toString('base64')}`;
}
