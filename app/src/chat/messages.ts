// 서버가 보내는 메시지. 공통 계약(docs/contracts/03-task-approval.md)의 카드 형식을 따름

// 승인 API(POST /api/tasks/{taskId}/approval)의 decision
export type Decision = 'APPROVE' | 'REJECT';

export type Field = { label: string; value: string };

export type Option = { id: string; label: string };

export type PlanPayload = {
  planVersion: number;
  siteOrigin: string;
  targetUrl: string;
  title: string;
  fields: Field[];
  reason: string;
  target: string; // 무엇을 제출하는지. 값(fields)과 구분해서 표시
};

export type ResultPayload = {
  planVersion: number;
  siteOrigin: string;
  targetUrl: string;
  status: 'DONE' | 'FAILED';
  title: string;
  fields: Field[];
};

export type QuestionPayload = { options: Option[] }; // 선택지가 없으면 빈 배열

export type SitePermissionPayload = { siteOrigin: string; options: Option[] };

export type HandoffPayload = {
  reason: 'LOGIN' | 'VERIFICATION' | 'CAPTCHA' | 'PAYMENT' | 'BLOCKED';
  siteOrigin: string;
  options: Option[];
};

// type에 따라 payload의 모양이 정해짐
type Card =
  | { type: 'TEXT'; payload: null }
  | { type: 'QUESTION'; payload: QuestionPayload }
  | { type: 'SITE_PERMISSION'; payload: SitePermissionPayload }
  | { type: 'PLAN'; payload: PlanPayload }
  | { type: 'HANDOFF'; payload: HandoffPayload }
  | { type: 'RESULT'; payload: ResultPayload };

export type Message = Card & {
  id: number;
  taskId: number;
  role: 'USER' | 'AGENT';
  content: string;
  createdAt: string;
};
