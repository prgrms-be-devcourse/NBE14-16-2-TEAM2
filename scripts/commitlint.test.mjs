import assert from 'node:assert/strict';
import { spawnSync } from 'node:child_process';
import { fileURLToPath } from 'node:url';

const root = fileURLToPath(new URL('../', import.meta.url));
const cases = [
  [true, '[HEDGEV2-1] feat: 할 일 조회 구현'],
  [true, '[HEDGEV2-2]fix: 오류 수정'],
  [true, '[HEDGEV2-3] refactor: 구조 개선'],
  [true, '[HEDGEV2-4] docs: 문서 작성'],
  [true, '[HEDGEV2-5] test: 테스트 추가'],
  [true, '[HEDGEV2-6] chore: 설정 변경'],
  [true, '[HEDGEV2-11]chore: 커밋 규칙 구현'],
  [true, '[HEDGEV2-120] feat: 요약\n\n상세 설명'],
  [false, 'feat: 티켓 누락'],
  [false, '[HEDGE-1] feat: 기존 프로젝트'],
  [false, '[PORK-1] feat: 다른 프로젝트'],
  [false, '[hedgev2-1] feat: 소문자'],
  [false, '[HEDGEV2-0] feat: 유효하지 않은 번호'],
  [false, '[HEDGEV2-01] feat: 선행 0'],
  [false, '[HEDGEV2-] feat: 번호 없음'],
  [false, '[HEDGEV2-1] perf: 미지원 타입'],
  [false, '[HEDGEV2-1]  feat: 공백 두 개'],
  [false, '[HEDGEV2-1] feat:설명'],
  [false, '[HEDGEV2-1] feat: '],
  [false, '[HEDGEV2-1] feat:  설명'],
  [false, 'Merge branch develop'],
  [false, 'fixup! [HEDGEV2-1] feat: 수정'],
  [false, 'Revert "[HEDGEV2-1] feat: 변경"'],
];

for (const [expected, message] of cases) {
  const result = spawnSync(process.execPath, ['node_modules/@commitlint/cli/cli.js'], {
    cwd: root,
    input: message,
    encoding: 'utf8',
  });
  if (result.error) throw result.error;
  assert.equal(result.status, expected ? 0 : 1, message + '\n' + result.stdout + result.stderr);
}
console.log(`${cases.length}/${cases.length} commit message cases passed`);
