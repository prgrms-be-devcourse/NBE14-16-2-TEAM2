import type { CommandErrorCode, ExecutionResult } from '@/browser/check-command';
import type { Command } from '@/browser/page-script';

// 폰에 남기는 실행 기록. 앱을 껐다 켜도 남아야 함
export type CommandRecords = {
  findResult: (commandId: number) => ExecutionResult | null;
  hasStarted: (commandId: number) => boolean;
  saveStarted: (command: Command) => void; // 저장하지 못했거나 이미 있으면 Error 발생
  saveResult: (commandId: number, result: ExecutionResult) => void;
};

// 같은 명령을 다시 받아도 한 번만 실행 (공통 계약 02의 D04)
// 기록을 다른 검사보다 먼저 확인. 나중에 확인하면 이미 누른 명령을 기한이 지나 실행하지 않은 것으로 잘못 답할 수 있음
export async function runOnce(
  command: Command,
  records: CommandRecords,
  check: () => Promise<CommandErrorCode | null>,
  run: () => Promise<ExecutionResult>,
): Promise<ExecutionResult> {
  const saved = findResult(command, records);
  if (saved) {
    return saved;
  }
  if (command.isWrite && mayHaveStarted(command, records)) {
    return unclearFailure(command);
  }

  const errorCode = await check();
  if (errorCode) {
    return { status: 'FAILED', errorCode, screen: null };
  }

  if (command.isWrite) {
    try {
      records.saveStarted(command);
    } catch {
      // 기록 없이 누르면 앱이 꺼졌을 때 다시 누를 수 있음. 아직 시작하지 않았으므로 RESULT_UNKNOWN이 아님
      return { status: 'FAILED', errorCode: 'PAGE_LOAD_FAILED', screen: null };
    }
  }

  const result = await run();
  try {
    records.saveResult(command.commandId, result);
  } catch {
    // 결과가 없으면 STARTED만 남음. 다시 받아도 실행하지 않으므로 안전함
  }
  return result;
}

// 실행됐는지 알 수 없는 실패. 읽기는 다시 해도 되지만, 쓰기는 이미 반영됐을 수 있어 다시 실행하지 않음 (안건 Q11)
export function unclearFailure(command: Command): ExecutionResult {
  return {
    status: 'FAILED',
    errorCode: command.isWrite ? 'RESULT_UNKNOWN' : 'PAGE_LOAD_FAILED',
    screen: null,
  };
}

// 결과를 읽지 못하면 없는 것으로 봄. 쓰기를 다시 실행할지는 STARTED로 판단
function findResult(command: Command, records: CommandRecords): ExecutionResult | null {
  try {
    return records.findResult(command.commandId);
  } catch {
    return null;
  }
}

// 기록을 읽지 못하면 시작한 것으로 봄
function mayHaveStarted(command: Command, records: CommandRecords): boolean {
  try {
    return records.hasStarted(command.commandId);
  } catch {
    return true;
  }
}
