// 이미 누른 카드. 화면을 다시 그리기 전에 또 눌러도 막히도록 누른 즉시 잠금
// 카드마다 따로 잠가, 다른 카드의 답이 먼저 와도 풀리지 않음
export function createPlanLocks(onChange: (locked: ReadonlySet<string>) => void) {
  const locked = new Set<string>();

  return {
    // 처음 눌렀으면 true. 이미 잠겨 있으면 false이고, 요청을 보내면 안 됨
    lock(cardKey: string): boolean {
      if (locked.has(cardKey)) {
        return false;
      }
      locked.add(cardKey);
      onChange(new Set(locked));
      return true;
    },
    unlock(cardKey: string) {
      if (locked.delete(cardKey)) {
        onChange(new Set(locked));
      }
    },
  };
}

// 질문, 사이트 허용, 직접 하기 카드
export function toAnswerKey(messageId: number): string {
  return `answer:${messageId}`;
}

export function toPlanKey(taskId: number, planVersion: number): string {
  return `${taskId}:${planVersion}`;
}
