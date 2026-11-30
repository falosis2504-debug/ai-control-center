// Thin fetch wrapper. Token lives in localStorage (operator console on a trusted/internal network).
export class ApiError extends Error {
  constructor(public status: number, public code: string, message: string, public details?: unknown) { super(message) }
}

export const auth = {
  get token(): string | null { return localStorage.getItem('acc.token') },
  set(t: string | null) { t ? localStorage.setItem('acc.token', t) : localStorage.removeItem('acc.token') },
}

async function req<T>(method: string, path: string, body?: unknown): Promise<T> {
  const res = await fetch('/api/v1' + path, {
    method,
    headers: { 'Content-Type': 'application/json', ...(auth.token ? { Authorization: 'Bearer ' + auth.token } : {}) },
    body: body === undefined ? undefined : JSON.stringify(body),
  })
  if (res.status === 401) {
    auth.set(null)
    if (location.pathname !== '/login') location.href = '/login'
    throw new ApiError(401, 'UNAUTHORIZED', 'Session expired')
  }
  const text = await res.text()
  const data = text ? JSON.parse(text) : null
  if (!res.ok) throw new ApiError(res.status, data?.error?.code ?? 'HTTP_' + res.status, data?.error?.message ?? res.statusText, data?.error?.details)
  return data as T
}

export const api = {
  get: <T = any>(p: string) => req<T>('GET', p),
  post: <T = any>(p: string, b: unknown = {}) => req<T>('POST', p, b),
  patch: <T = any>(p: string, b: unknown) => req<T>('PATCH', p, b),
  put: <T = any>(p: string, b: unknown) => req<T>('PUT', p, b),
  del: <T = any>(p: string) => req<T>('DELETE', p),
}

export function qs(o: Record<string, unknown>): string {
  const p = Object.entries(o).filter(([, v]) => v !== undefined && v !== null && v !== '').map(([k, v]) => `${encodeURIComponent(k)}=${encodeURIComponent(String(v))}`)
  return p.length ? '?' + p.join('&') : ''
}
