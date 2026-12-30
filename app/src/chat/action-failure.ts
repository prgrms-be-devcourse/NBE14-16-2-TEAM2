// 요청이나 승인이 실패했을 때 어떻게 할지. status는 서버의 HTTP 상태이고, 응답을 받지 못했으면 null

// 화면이 서버보다 오래됐는지. 제안이 바뀌었거나 이미 끝난 작업이면 서버가 409로 답함 (공통 계약 03)
// 이때는 대화를 다시 조회해 보여 주기만 함. 새 제안을 자동으로 승인하지 않음
export function isOutdated(status: number | null): boolean {
  return status === 409;
}

// 서버에 반영됐는지 알 수 없는 실패인지
export function isUnclear(status: number | null): boolean {
  return status === null || status >= 500;
}
