export interface ApiEnvelope<T> {
  code?: number;
  message?: string;
  data?: T;
  traceId?: string;
  timestamp?: string;
}

export class ApiError extends Error {
  readonly code: number;
  readonly httpStatus: number;
  readonly traceId?: string;

  constructor(message: string, code: number, httpStatus: number, traceId?: string) {
    super(message);
    this.name = 'ApiError';
    this.code = code;
    this.httpStatus = httpStatus;
    this.traceId = traceId;
  }
}

type AuthHandler = () => void;

let onUnauthorizedHandler: AuthHandler | null = null;
let onTotpRequiredHandler: AuthHandler | null = null;

export function registerAuthHandlers(handlers: {
  onUnauthorized: AuthHandler;
  onTotpRequired: AuthHandler;
}): void {
  onUnauthorizedHandler = handlers.onUnauthorized;
  onTotpRequiredHandler = handlers.onTotpRequired;
}

export interface RequestOptions {
  method?: 'GET' | 'POST' | 'PUT' | 'DELETE';
  query?: Record<string, string | number | boolean | undefined | null>;
  body?: unknown;
  headers?: Record<string, string>;
  skipAuthRedirect?: boolean;
}

function buildUrl(path: string, query?: RequestOptions['query']): string {
  if (!query) return path;
  const params = new URLSearchParams();
  for (const [key, value] of Object.entries(query)) {
    if (value !== undefined && value !== null && value !== '') {
      params.set(key, String(value));
    }
  }
  const qs = params.toString();
  return qs ? `${path}?${qs}` : path;
}

export async function apiRequest<T>(path: string, options: RequestOptions = {}): Promise<T> {
  const { method = 'GET', query, body, headers = {}, skipAuthRedirect = false } = options;
  const url = buildUrl(path, query);
  const requestHeaders: Record<string, string> = {
    Accept: 'application/json',
    ...headers,
  };

  let requestBody: BodyInit | undefined;
  if (body instanceof FormData) {
    requestBody = body;
  } else if (body !== undefined) {
    requestHeaders['Content-Type'] = 'application/json';
    requestBody = JSON.stringify(body);
  }

  let response: Response;
  try {
    response = await fetch(url, {
      method,
      credentials: 'include',
      headers: requestHeaders,
      body: requestBody,
    });
  } catch {
    throw new ApiError('无法连接到后端服务，请检查网络或服务状态', -1, 0);
  }

  let payload: ApiEnvelope<T> | null = null;
  try {
    payload = (await response.json()) as ApiEnvelope<T>;
  } catch {
    payload = null;
  }

  const bizCode = payload?.code ?? (response.ok ? 0 : response.status);
  const message = payload?.message ?? `请求失败（HTTP ${response.status}）`;

  if (!skipAuthRedirect) {
    if (bizCode === 20003 || (response.status === 401 && bizCode !== 20001)) {
      onUnauthorizedHandler?.();
    } else if (response.status === 403 && bizCode === 20002) {
      onTotpRequiredHandler?.();
    } else if (bizCode === 20002) {
      onTotpRequiredHandler?.();
    }
  }

  if (!response.ok || bizCode !== 0) {
    throw new ApiError(message, bizCode, response.status, payload?.traceId);
  }

  return payload?.data as T;
}

export function getErrorMessage(error: unknown, fallback = '操作失败'): string {
  if (error instanceof ApiError) {
    return error.message || fallback;
  }
  if (error instanceof Error) {
    return error.message || fallback;
  }
  return fallback;
}
