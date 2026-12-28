// 보낸 요청과 그때 쓴 Idempotency-Key
export type SentRequest = { key: string; content: string };

// 반영됐는지 모르는 요청(unclear)과 내용이 같으면 같은 키를 씀. 서버가 이미 받았으면 두 번 처리하지 않음
export function toRequest(
  unclear: SentRequest | null,
  content: string,
  createKey: () => string,
): SentRequest {
  return unclear?.content === content ? unclear : { key: createKey(), content };
}
