import { resolveApiRoute } from './routes'

export type ApiRequest = {
  method?: 'GET' | 'POST' | 'PUT' | 'PATCH'
  json?: unknown
  accessToken?: string
  csrfToken?: string
  signal?: AbortSignal
}

export type ApiTransport = (path: string, options?: ApiRequest) => Promise<Response>

const requestTimeoutMs = 10_000

export async function requestApi(path: string, options: ApiRequest = {}): Promise<Response> {
  const { method = 'GET', json, accessToken, csrfToken, signal } = options
  const route = resolveApiRoute(method, path)
  if (!route) throw new TypeError('Invalid API route')

  const headers = new Headers({ Accept: 'application/json, application/problem+json' })
  if (accessToken) headers.set('Authorization', `Bearer ${accessToken}`)
  if (csrfToken && route.csrf) headers.set('X-CSRF-Token', csrfToken)
  if (json !== undefined) headers.set('Content-Type', 'application/json')

  const timeout = AbortSignal.timeout(requestTimeoutMs)
  return fetch(path, {
    method,
    headers,
    body: json === undefined ? undefined : JSON.stringify(json),
    cache: 'no-store',
    credentials: route.cookies ? 'same-origin' : 'omit',
    mode: 'same-origin',
    redirect: 'error',
    signal: signal ? AbortSignal.any([signal, timeout]) : timeout,
  })
}
