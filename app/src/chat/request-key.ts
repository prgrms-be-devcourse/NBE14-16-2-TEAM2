export type SentRequest = { key: string; content: string };

// 요청마다 Idempotency-Key를 기억함. 내용이 같으면 같은 키를 써서 서버가 이미 받은 요청인지 알 수 있게 함
// 키는 앱을 켠 동안만 기억함. 앱을 다시 켜면 대화를 보고 반영됐는지 확인해야 함
export function createRequestKeys(createKey: () => string) {
  const keys = new Map<string, string>(); // 보내는 중이거나 반영됐는지 모르는 요청

  return {
    start(content: string): SentRequest {
      const key = keys.get(content) ?? createKey();
      keys.set(content, key);
      return { key, content };
    },
    // 반영됐는지 모르면 키를 남기고, 결과를 알면 그 요청의 키만 지움. 다른 요청의 키는 그대로 둠
    finish({ key, content }: SentRequest, isUnclear: boolean) {
      if (isUnclear) {
        keys.set(content, key);
      } else if (keys.get(content) === key) {
        keys.delete(content);
      }
    },
  };
}
