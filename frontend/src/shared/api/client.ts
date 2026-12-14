import { resolveApiRoute } from './routes'
import { isAppointmentReservation } from '../../features/appointments/data-access/routes'

export type ApiRequest = {
  method?: 'GET' | 'POST' | 'PUT' | 'PATCH' | 'DELETE'
  json?: unknown
  accessToken?: string
  csrfToken?: string
  idempotencyKey?: string
  signal?: AbortSignal
  body?: BodyInit
  accept?: string
  contentType?: string
  headers?: HeadersInit
}

export type ApiTransport = (path: string, options?: ApiRequest) => Promise<Response>

const requestTimeoutMs = 10_000

function webApiOrigin() {
  const configuredOrigin = import.meta.env.VITE_WEB_API_ORIGIN
  if (!configuredOrigin || import.meta.env.MODE === 'qa-tunnel') return undefined

  const url = new URL(configuredOrigin)
  if (url.protocol !== 'https:' || ![url.origin, `${url.origin}/`].includes(configuredOrigin)) {
    throw new TypeError('Web API endpoint must be an HTTPS origin')
  }
  return url.origin
}

export async function requestApi(path: string, options: ApiRequest = {}): Promise<Response> {
  const { method = 'GET', json, accessToken, csrfToken, idempotencyKey, signal, body, accept, contentType, headers: extraHeaders } = options
  const route = resolveApiRoute(method, path)
  if (!route) throw new TypeError('Invalid API route')

  const headers = new Headers({ Accept: accept ?? 'application/json, application/problem+json' })
  if (accessToken) headers.set('Authorization', `Bearer ${accessToken}`)
  if (csrfToken && route.csrf) headers.set('X-CSRF-Token', csrfToken)
  if (idempotencyKey && isAppointmentReservation(method, path))
    headers.set('Idempotency-Key', idempotencyKey)
  if (json !== undefined) headers.set('Content-Type', 'application/json')
  if (contentType) headers.set('Content-Type', contentType)
  if (extraHeaders) new Headers(extraHeaders).forEach((value, key) => headers.set(key, value))

  const origin = webApiOrigin()
  const crossOrigin = origin !== undefined && origin !== globalThis.location?.origin
  const timeout = AbortSignal.timeout(requestTimeoutMs)
  return fetch(origin ? `${origin}${path}` : path, {
    method,
    headers,
    body: body ?? (json === undefined ? undefined : JSON.stringify(json)),
    cache: 'no-store',
    credentials: route.cookies ? (crossOrigin ? 'include' : 'same-origin') : 'omit',
    mode: crossOrigin ? 'cors' : 'same-origin',
    redirect: 'error',
    signal: signal ? AbortSignal.any([signal, timeout]) : timeout,
  })
}
