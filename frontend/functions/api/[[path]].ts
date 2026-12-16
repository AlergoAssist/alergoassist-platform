import { resolveApiRoute } from '../../src/shared/api/routes.ts'
import { isAppointmentReservation } from '../../src/features/appointments/data-access/routes.ts'

type ProxyContext = {
  request: Request
  env: {
    PAGES_WEB_ORIGIN?: string
    API_ORIGIN?: string
    API_ORIGIN_SECRET?: string
    API_MTLS?: { fetch: typeof fetch }
  }
}

const upstreamTimeoutMs = 8_000
const qaPagesOrigin = 'https://alergoassist-qa.pages.dev'
const qaExecuteApiOrigin = 'https://flqxf66rti.execute-api.us-east-1.amazonaws.com'
const executeApiHost = /^[a-z0-9]+\.execute-api\./
const originHeader = 'X-Alergoassist-Origin'
const sessionCookies = new Set(['__Host-identity-csrf', '__Host-identity-refresh'])
const responsePolicy = { 'Cache-Control': 'no-store', 'X-Content-Type-Options': 'nosniff' }
const grpcContentType = 'application/grpc-web+proto'
const grpcAllowedHeaders =
  'Authorization,Content-Type,Accept,X-Grpc-Web,Grpc-Timeout,X-Correlation-ID'

function reject(status: number, title: string) {
  return Response.json(
    { status, title },
    {
      status,
      headers: { ...responsePolicy, 'Content-Type': 'application/problem+json' },
    },
  )
}

function mediaType(headers: Headers) {
  return headers.get('Content-Type')?.split(';', 1)[0].trim().toLowerCase()
}

function isSessionCookie(pair: string) {
  return sessionCookies.has(pair.split('=', 1)[0])
}

function copyHeaders(from: Headers, to: Headers, names: string[]) {
  for (const name of names) {
    const value = from.get(name)
    if (value !== null) to.set(name, value)
  }
}

function copySessionCookies(from: Headers, to: Headers) {
  for (const cookie of from.getSetCookie()) {
    const [pair, ...attributes] = cookie.split(';').map((part) => part.trim())
    const flags = attributes.map((part) => part.toLowerCase())
    if (
      isSessionCookie(pair) &&
      ['secure', 'httponly', 'path=/', 'samesite=strict'].every((flag) => flags.includes(flag)) &&
      !flags.some((flag) => /^domain\s*=/.test(flag))
    ) {
      to.append('Set-Cookie', cookie)
    }
  }
}

function isConsultationPath(path: string) {
  return /^\/grpc\/consultation\/alergoassist\.consultation\.v1\.ConsultationApi\/(?:CreateDraft|Get|UpdateDraft|Complete)$/u.test(
    path,
  )
}

function grpcPreflight(origin: string) {
  return new Response(null, {
    status: 204,
    headers: {
      ...responsePolicy,
      Allow: 'POST, OPTIONS',
      'Access-Control-Allow-Origin': origin,
      'Access-Control-Allow-Methods': 'POST, OPTIONS',
      'Access-Control-Allow-Headers': grpcAllowedHeaders,
      'Access-Control-Max-Age': '600',
      Vary: 'Origin',
    },
  })
}

export async function onRequest({ request, env }: ProxyContext): Promise<Response> {
  const url = new URL(request.url)
  const { method } = request
  const consultationPrefix = url.pathname.startsWith('/grpc/consultation/')
  const consultationPath = isConsultationPath(url.pathname)
  const consultation = consultationPath && (method === 'POST' || method === 'OPTIONS')
  const route = consultation
    ? { service: 'consultation', cookies: false, csrf: false }
    : consultationPrefix
      ? undefined
      : resolveApiRoute(method, url.pathname)
  if (url.protocol !== 'https:' || url.origin !== env.PAGES_WEB_ORIGIN || !route) {
    return reject(404, 'Not found')
  }

  const origin = request.headers.get('Origin')
  if (
    (origin === null ? method !== 'GET' : origin !== url.origin) ||
    request.headers.get('Sec-Fetch-Site') === 'cross-site' ||
    request.headers.has('X-Identity-Client')
  ) {
    return reject(403, 'Forbidden')
  }
  if (consultation && method === 'OPTIONS') return grpcPreflight(url.origin)
  if (consultation && mediaType(request.headers) !== grpcContentType) {
    return reject(415, 'Unsupported media type')
  }
  const requestMediaType = mediaType(request.headers)
  if (!consultation && requestMediaType !== undefined && requestMediaType !== 'application/json') {
    return reject(415, 'Unsupported media type')
  }

  const upstream = URL.parse(env.API_ORIGIN ?? '')
  if (
    upstream?.protocol !== 'https:' ||
    upstream.origin !== env.API_ORIGIN ||
    upstream.origin === url.origin
  ) {
    return reject(503, 'API unavailable')
  }

  const { API_MTLS: mtls, API_ORIGIN_SECRET: originSecret } = env
  const qa =
    url.origin === qaPagesOrigin &&
    upstream.origin === qaExecuteApiOrigin &&
    !mtls &&
    typeof originSecret === 'string' &&
    /^[0-9a-f]{64}$/.test(originSecret)
  if (!qa && (!mtls || originSecret !== undefined || executeApiHost.test(upstream.hostname))) {
    return reject(503, 'API unavailable')
  }
  upstream.pathname = url.pathname
  upstream.search = url.search

  const headers = new Headers()
  copyHeaders(
    request.headers,
    headers,
    consultation
      ? [
          'Accept',
          'Authorization',
          'Content-Type',
          'Origin',
          'X-Grpc-Web',
          'Grpc-Timeout',
          'X-Correlation-ID',
        ]
      : ['Accept', 'Authorization', 'Content-Type', 'Origin'],
  )
  if (isAppointmentReservation(method, url.pathname)) {
    copyHeaders(request.headers, headers, ['Idempotency-Key'])
  }
  if (qa) headers.set(originHeader, originSecret)
  if (route.csrf) copyHeaders(request.headers, headers, ['X-CSRF-Token'])
  if (route.cookies) {
    const cookies = request.headers
      .get('Cookie')
      ?.split(';')
      .map((pair) => pair.trim())
    const session = cookies?.filter(isSessionCookie).join('; ')
    if (session) headers.set('Cookie', session)
  }

  let response: Response
  try {
    const fetchOrigin = mtls ? mtls.fetch.bind(mtls) : fetch
    response = await fetchOrigin(upstream, {
      method,
      headers,
      body: request.body,
      redirect: 'manual',
      cache: 'no-store',
      signal: AbortSignal.timeout(upstreamTimeoutMs),
    })
  } catch {
    return reject(503, 'API unavailable')
  }

  const responseType = mediaType(response.headers)
  const validGrpcResponse = consultation && responseType === grpcContentType
  if (
    (response.status >= 300 && response.status < 400) ||
    (consultation
      ? !validGrpcResponse
      : response.body &&
        !['application/json', 'application/problem+json'].includes(responseType ?? ''))
  ) {
    await response.body?.cancel().catch(() => undefined)
    return reject(502, 'Unexpected API response')
  }

  const result = new Headers(responsePolicy)
  copyHeaders(
    response.headers,
    result,
    consultation
      ? ['Content-Type', 'Content-Encoding', 'Grpc-Status', 'Grpc-Message']
      : ['Content-Type', 'Content-Encoding', 'Retry-After'],
  )
  if (consultation) result.set('Access-Control-Allow-Origin', url.origin)
  if (route.cookies) {
    copyHeaders(response.headers, result, ['X-CSRF-Token'])
    copySessionCookies(response.headers, result)
  }
  const createdLocation = response.status === 201 && response.headers.get('Location')
  const location = createdLocation ? URL.parse(createdLocation, upstream) : null
  if (location?.origin === upstream.origin && resolveApiRoute('GET', location.pathname)) {
    result.set('Location', `${location.pathname}${location.search}`)
  }
  return new Response(response.body, { status: response.status, headers: result })
}
