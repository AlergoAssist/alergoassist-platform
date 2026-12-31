import { Capacitor, CapacitorHttp } from '@capacitor/core'
import { isAppointmentReservation } from '../../features/appointments/data-access/routes'
import { resolveApiRoute } from './routes'
import type { ApiRequest } from './client'

const requestTimeoutMs = 10_000

function base64Encode(bytes: Uint8Array) {
  let binary = ''
  for (let offset = 0; offset < bytes.length; offset += 0x8000)
    binary += String.fromCharCode(...bytes.subarray(offset, offset + 0x8000))
  return btoa(binary)
}

function base64Decode(value: string) {
  const binary = atob(value)
  const bytes = new Uint8Array(binary.length)
  for (let index = 0; index < binary.length; index++) bytes[index] = binary.charCodeAt(index)
  return bytes
}

function resolveBaseUrl(service: 'identity' | 'patient' | 'appointment' | 'consultation' | 'notification') {
  const value = {
    identity: import.meta.env.VITE_NATIVE_IDENTITY_URL,
    patient: import.meta.env.VITE_NATIVE_PATIENT_URL,
    appointment: import.meta.env.VITE_NATIVE_APPOINTMENT_URL,
    consultation: import.meta.env.VITE_NATIVE_CONSULTATION_GRPC_WEB_URL,
    notification: import.meta.env.VITE_NATIVE_NOTIFICATION_URL,
  }[service]

  if (!value) {
    throw new Error('Native API endpoint is not configured')
  }

  const url = new URL(value)

  if (url.protocol !== 'https:' && url.protocol !== 'http:') {
    throw new Error('Invalid native API protocol')
  }

  if (url.username || url.password || url.pathname !== '/' || url.search || url.hash) {
    throw new Error('Invalid native API endpoint')
  }

  if (
    url.protocol === 'http:' &&
    (import.meta.env.MODE !== 'mobile-local' || url.hostname !== '10.0.2.2')
  ) {
    throw new Error('HTTPS is required')
  }

  return url.origin
}

export async function requestNativeApi(path: string, options: ApiRequest = {}): Promise<Response> {
  if (Capacitor.getPlatform() !== 'android') {
    throw new Error('Android platform required')
  }

  const { method = 'GET', json, accessToken, idempotencyKey, signal, body: requestBody, accept, contentType, headers: extraHeaders } = options

  const route = resolveApiRoute(method, path)

  if (!route) throw new TypeError('Invalid API route')

  signal?.throwIfAborted()

  if (route.service === 'consultation') {
    const headers = new Headers(extraHeaders)
    headers.set('Accept', accept ?? 'application/json, application/problem+json')
    if (accessToken) headers.set('Authorization', `Bearer ${accessToken}`)
    if (contentType) headers.set('Content-Type', contentType)
    const body = requestBody instanceof Uint8Array ? requestBody : undefined
    if (!body) throw new TypeError('Native gRPC-Web requests require a binary body')
    const result = await CapacitorHttp.request({
      url: `${resolveBaseUrl(route.service)}${path}`,
      method,
      headers: Object.fromEntries(headers.entries()),
      data: base64Encode(body),
      dataType: 'file',
      responseType: 'arraybuffer',
      connectTimeout: requestTimeoutMs,
      readTimeout: requestTimeoutMs,
      disableRedirects: true,
    })
    signal?.throwIfAborted()
    const responseBody = typeof result.data === 'string' ? base64Decode(result.data) : null
    return new Response(responseBody, { status: result.status, headers: result.headers })
  }

  const headers: Record<string, string> = {
    Accept: 'application/json, application/problem+json',
    'Cache-Control': 'no-store',
  }

  if (route.service === 'identity') {
    headers['X-Identity-Client'] = 'native'
  }

  if (accessToken) {
    headers.Authorization = `Bearer ${accessToken}`
  }

  if (idempotencyKey && isAppointmentReservation(method, path))
    headers['Idempotency-Key'] = idempotencyKey

  if (json !== undefined) {
    headers['Content-Type'] = 'application/json'
  }

  const result = await CapacitorHttp.request({
    url: `${resolveBaseUrl(route.service)}${path}`,
    method,
    headers,
    data: json,
    connectTimeout: requestTimeoutMs,
    readTimeout: requestTimeoutMs,
    disableRedirects: true,
    responseType: 'text',
  })

  signal?.throwIfAborted()

  if (result.status >= 300 && result.status < 400) {
    throw new Error('Unexpected API redirect')
  }

  const noBody = result.status === 204 || result.status === 205

  const body = noBody
    ? null
    : typeof result.data === 'string'
      ? result.data
      : (JSON.stringify(result.data) ?? null)

  const responseHeaders = new Headers(result.headers)
  responseHeaders.delete('Set-Cookie')
  responseHeaders.delete('X-CSRF-Token')
  return new Response(body, { status: result.status, headers: responseHeaders })
}
