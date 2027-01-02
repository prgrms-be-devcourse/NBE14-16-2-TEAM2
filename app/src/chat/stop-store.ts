import { Directory, File, Paths } from 'expo-file-system';

import type { StopRecords } from '@/chat/task-stops';

// 사용자가 멈춘 작업. 작업마다 빈 파일 하나이고, 파일이 있으면 멈춘 것으로 봄
// SecureStore를 쓰지 않는 이유: Android에서 디스크에 저장하지 못해도 오류가 나지 않음
const stoppedDirectory = new Directory(Paths.document, 'stopped-tasks');

// 저장하거나 지우지 못해도 앱을 켠 동안에는 메모리의 기록으로 막으므로 Error를 내지 않음
export const stopRecords: StopRecords = {
  // 읽지 못하면 없는 것으로 봄
  findAll() {
    try {
      const files = stoppedDirectory.exists ? stoppedDirectory.list() : [];
      return files.map(({ name }) => Number(name)).filter(Number.isInteger);
    } catch {
      return [];
    }
  },

  save(taskId) {
    try {
      const file = stoppedFile(taskId);
      if (!file.exists) {
        file.create({ intermediates: true });
      }
    } catch {
      // 앱을 다시 켜면 이 작업이 다시 진행될 수 있음
    }
  },

  remove(taskId) {
    try {
      const file = stoppedFile(taskId);
      if (file.exists) {
        file.delete();
      }
    } catch {
      // 앱을 다시 켜면 멈춘 것으로 보임. 사용자가 이어서 하기를 다시 누르면 됨
    }
  },
};

function stoppedFile(taskId: number) {
  return new File(stoppedDirectory, String(taskId));
}
