import { Directory, File, Paths } from 'expo-file-system';
import * as SecureStore from 'expo-secure-store';

import type { UnsentResult } from '@/browser/command-loop';
import type { CommandRecords } from '@/browser/command-record';

const RESULT_KEY = 'commandResult';
const RECORD_KEEP_MS = 24 * 60 * 60 * 1_000; // 서버는 30초가 지난 명령을 다시 주지 않으므로 하루면 충분함

// 시작 기록은 명령마다 파일 하나. 파일이 있으면 시작한 것으로 봄
// SecureStore를 쓰지 않는 이유: Android에서 디스크에 저장하지 못해도 오류가 나지 않음
const startedDirectory = new Directory(Paths.document, 'started-commands');

export const commandRecords: CommandRecords = {
  // 결과에는 화면 글이 있으므로 암호화해 마지막 하나만 저장
  findResult(commandId) {
    const saved = readSavedResult();
    return saved?.commandId === commandId ? saved.result : null;
  },

  hasStarted(commandId) {
    return startedFile(commandId).exists;
  },

  saveStarted({ commandId, taskId, planVersion }) {
    const file = startedFile(commandId);
    file.create({ intermediates: true }); // 이미 있으면 Error 발생
    file.writeSync(JSON.stringify({ commandId, taskId, planVersion, status: 'STARTED' }));
  },

  saveResult(commandId, result) {
    SecureStore.setItem(RESULT_KEY, JSON.stringify({ commandId, result }));
  },
};

// 보내고 나면 지우므로, 남아 있으면 아직 보내지 못한 결과. 읽지 못하면 없는 것으로 봄
export function findSavedResult(): UnsentResult | null {
  try {
    return readSavedResult();
  } catch {
    return null;
  }
}

// 결과를 보낸 뒤 화면 글이 폰에 남지 않게 지움
export async function clearSavedResult() {
  try {
    await SecureStore.deleteItemAsync(RESULT_KEY);
  } catch {
    // 남아 있으면 화면을 다시 열 때 한 번 더 보냄. 서버는 같은 결과를 무시함
  }
}

export function removeOldRecords() {
  try {
    for (const file of startedDirectory.exists ? startedDirectory.list() : []) {
      if (file instanceof File && Date.now() - (file.modificationTime ?? Date.now()) > RECORD_KEEP_MS) {
        file.delete();
      }
    }
  } catch {
    // 남아 있어도 같은 명령을 다시 실행하지 않을 뿐임
  }
}

function readSavedResult(): UnsentResult | null {
  const saved = SecureStore.getItem(RESULT_KEY);
  return saved === null ? null : (JSON.parse(saved) as UnsentResult);
}

function startedFile(commandId: number) {
  return new File(startedDirectory, `${commandId}.json`);
}
