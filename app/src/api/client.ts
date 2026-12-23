// 서버 요청을 한곳에서 처리하는 공통 함수. 화면에서는 fetch를 직접 쓰지 않음

const TIMEOUT_MS = 10_000;

type FieldError = { field: string; reason: string };

// 백엔드의 ErrorResponse와 같은 형식
type ErrorBody = {
  code: string;
  message: string;
  errors?: FieldError[];
  details?: Record<string, unknown>;
};

// 서버의 code 외에 앱에서 만드는 code
//   APP_API_URL_MISSING: .env에 서버 주소가 없음
//   APP_NETWORK_ERROR: 서버에 연결하지 못함
//   APP_TIMEOUT: 제한 시간 안에 응답이 없음
//   APP_INVALID_RESPONSE: 약속한 형식이 아닌 응답
export class ApiError extends Error {
  readonly code: string;
  readonly status: number | null; // 응답을 받지 못했으면 null
  readonly errors: FieldError[];
  readonly details: Record<string, unknown>;

  constructor(body: ErrorBody, status: number | null = null) {
    super(body.message);
    this.name = 'ApiError';
    this.code = body.code;
    this.status = status;
    this.errors = body.errors ?? [];
    this.details = body.details ?? {};
  }
}

type RequestOptions = {
  method?: 'GET' | 'POST' | 'PUT' | 'PATCH' | 'DELETE';
  body?: unknown;
  headers?: Record<string, string>;
};

// 성공하면 응답 본문을 반환하고, 실패하면 항상 ApiError를 던짐. 본문이 없는 응답(204)은 undefined
export async function apiRequest<T>(path: string, options: RequestOptions = {}): Promise<T> {
  const baseUrl = process.env.EXPO_PUBLIC_API_URL;
  if (!baseUrl) {
    throw new ApiError({
      code: 'APP_API_URL_MISSING',
      message: '서버 주소가 없어요. app/.env를 확인해 주세요.',
    });
  }

  const { status, ok, text } = await send(`${baseUrl.replace(/\/+$/, '')}${path}`, options);
  const body = parseJson(text, status);

  if (!ok) {
    throw new ApiError(isErrorBody(body) ? body : invalidResponse(status), status);
  }
  return body as T;
}

async function send(url: string, { method = 'GET', body, headers }: RequestOptions) {
  const controller = new AbortController();
  const timer = setTimeout(() => controller.abort(), TIMEOUT_MS);

  try {
    const response = await fetch(url, {
      method,
      headers: {
        Accept: 'application/json',
        ...(body === undefined ? {} : { 'Content-Type': 'application/json' }),
        ...headers,
      },
      body: body === undefined ? undefined : JSON.stringify(body),
      signal: controller.signal,
    });
    return { status: response.status, ok: response.ok, text: await response.text() };
  } catch {
    throw new ApiError(
      controller.signal.aborted
        ? { code: 'APP_TIMEOUT', message: '서버가 응답하지 않아요. 잠시 후 다시 시도해 주세요.' }
        : { code: 'APP_NETWORK_ERROR', message: '서버에 연결하지 못했어요.' },
    );
  } finally {
    clearTimeout(timer);
  }
}

function parseJson(text: string, status: number): unknown {
  if (!text) {
    return undefined;
  }
  try {
    return JSON.parse(text);
  } catch {
    throw new ApiError(invalidResponse(status), status);
  }
}

function isErrorBody(body: unknown): body is ErrorBody {
  return (
    typeof body === 'object' &&
    body !== null &&
    'code' in body &&
    typeof body.code === 'string' &&
    'message' in body &&
    typeof body.message === 'string'
  );
}

function invalidResponse(status: number): ErrorBody {
  return { code: 'APP_INVALID_RESPONSE', message: `서버가 예상과 다르게 응답했어요. (HTTP ${status})` };
}
