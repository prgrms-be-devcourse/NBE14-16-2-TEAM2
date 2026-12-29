export type SentRequest = { key: string; content: string };

// 요청마다 Idempotency-Key를 기억함. 내용이 같으면 같은 키를 써서 서버가 이미 받은 요청인지 알 수 있게 함
// 키는 앱을 켠 동안만 기억함. 앱을 다시 켜면 대화를 보고 반영됐는지 확인해야 함
// T: 반영됐는지 나중에 확인하는 데 쓸 기록
export function createRequestKeys<T>(createKey: () => string) {
  // 보내는 중이거나(unclear가 null) 반영됐는지 모르는 요청
  const requests = new Map<string, { key: string; unclear: T | null }>();

  return {
    start(content: string): SentRequest {
      const key = requests.get(content)?.key ?? createKey();
      requests.set(content, { key, unclear: null });
      return { key, content };
    },
    // 반영됐는지 모르면 키를 남기고, 결과를 알면(unclear가 null) 그 요청의 키만 지움. 다른 요청의 키는 그대로 둠
    finish({ key, content }: SentRequest, unclear: T | null) {
      if (unclear !== null) {
        requests.set(content, { key, unclear });
      } else if (requests.get(content)?.key === key) {
        requests.delete(content);
      }
    },
    // 반영된 것을 확인한 요청의 키를 지움. 남겨 두면 같은 글로 새로 요청해도 서버가 앞의 요청으로 봄
    forget(isReflected: (unclear: T) => boolean) {
      for (const [content, { unclear }] of requests) {
        if (unclear !== null && isReflected(unclear)) {
          requests.delete(content);
        }
      }
    },
  };
}
