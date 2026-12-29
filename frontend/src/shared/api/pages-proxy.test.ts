import { describe, expect, it, vi } from 'vitest'
import { onRequest } from '../../../functions/api/[[path]].ts'

const web = 'https://web.example.test'
const api = 'https://api.example.test'
const qaWeb = 'https://alergoassist-qa.pages.dev'
const qaApi = 'https://flqxf66rti.execute-api.us-east-1.amazonaws.com'
const originHeader = 'X-Alergoassist-Origin'
const originSecret = 'ab'.repeat(32)
const patient = '/api/v1/patients/829e7895-7f47-4a4a-8918-944fd9bf2496'
const csrf = '__Host-identity-csrf=synthetic; Path=/; Secure; HttpOnly; SameSite=Strict'
const refresh =
  '__Host-identity-refresh=synthetic; Path=/; Expires=Mon, 30 Nov 2026 00:00:00 GMT; Secure; HttpOnly; SameSite=Strict'

function grpcFrame(flags: number, payload: Uint8Array) {
  const frame = new Uint8Array(5 + payload.length)
  frame[0] = flags
  new DataView(frame.buffer).setUint32(1, payload.length)
  frame.set(payload, 5)
  return frame
}

function grpcTrailer(status: string, message: string) {
  return grpcFrame(
    0x80,
    new TextEncoder().encode(`grpc-status: ${status}\r\ngrpc-message: ${message}\r\n`),
  )
}

function fixture(upstream = Response.json({})) {
  const fetch = vi.fn<typeof globalThis.fetch>().mockResolvedValue(upstream)
  const env = { PAGES_WEB_ORIGIN: web, API_ORIGIN: api, API_MTLS: { fetch } }
  const send = (path: string, init?: RequestInit) =>
    onRequest({ request: new Request(`${web}${path}`, init), env })
  return { env, fetch, send }
}

describe('QA Pages API proxy', () => {
  it('sends the configured secret only to the QA AWS endpoint and ignores the browser value', async () => {
    const upstream = Response.json({}, { headers: { [originHeader]: originSecret } })
    const fetchOrigin = vi.fn<typeof fetch>().mockResolvedValue(upstream)
    vi.stubGlobal('fetch', fetchOrigin)
    try {
      const response = await onRequest({
        request: new Request(`${qaWeb}/api/v1/auth/refresh`, {
          method: 'POST',
          headers: {
            [originHeader]: 'browser-value',
            Origin: qaWeb,
            Cookie: '__Host-identity-refresh=synthetic',
            'X-CSRF-Token': 'synthetic-csrf',
          },
        }),
        env: { PAGES_WEB_ORIGIN: qaWeb, API_ORIGIN: qaApi, API_ORIGIN_SECRET: originSecret },
      })
      const [target, init] = fetchOrigin.mock.calls[0]
      expect(String(target)).toBe(`${qaApi}/api/v1/auth/refresh`)
      expect(Object.fromEntries(new Headers(init?.headers))).toEqual({
        [originHeader.toLowerCase()]: originSecret,
        origin: qaWeb,
        cookie: '__Host-identity-refresh=synthetic',
        'x-csrf-token': 'synthetic-csrf',
      })
      expect(init).toMatchObject({ redirect: 'manual', cache: 'no-store' })
      expect(response.headers.has(originHeader)).toBe(false)
    } finally {
      vi.unstubAllGlobals()
    }
  })

  it('fails closed on missing secrets, unexpected AWS hosts or a mixed transport configuration', async () => {
    const fetchOrigin = vi.fn<typeof fetch>()
    vi.stubGlobal('fetch', fetchOrigin)
    try {
      const env = { PAGES_WEB_ORIGIN: qaWeb, API_ORIGIN: qaApi, API_ORIGIN_SECRET: originSecret }
      for (const overrides of [
        { API_ORIGIN_SECRET: undefined },
        { API_ORIGIN_SECRET: 'invalid' },
        { API_ORIGIN: 'https://other.execute-api.us-east-1.amazonaws.com' },
        { API_ORIGIN: `${qaApi}.other.example.test` },
        { API_ORIGIN: api },
        { API_MTLS: { fetch: fetchOrigin } },
        { API_MTLS: { fetch: fetchOrigin }, API_ORIGIN_SECRET: undefined },
        { PAGES_WEB_ORIGIN: web },
      ]) {
        const request = new Request(`${overrides.PAGES_WEB_ORIGIN ?? qaWeb}${patient}`)
        expect((await onRequest({ request, env: { ...env, ...overrides } })).status).toBe(503)
      }
      expect(fetchOrigin).not.toHaveBeenCalled()
    } finally {
      vi.unstubAllGlobals()
    }
  })

  it('forwards browser credentials to the fixed mTLS origin and preserves separate session cookies', async () => {
    const upstream = Response.json(
      { accessToken: 'synthetic' },
      {
        headers: { 'Cache-Control': 'public', 'X-CSRF-Token': 'synthetic-csrf' },
      },
    )
    upstream.headers.append('Set-Cookie', csrf)
    upstream.headers.append('Set-Cookie', refresh)
    upstream.headers.append('Set-Cookie', refresh.replace('SameSite=Strict', 'SameSite=None'))
    upstream.headers.append(
      'Set-Cookie',
      'unrelated=synthetic; Path=/; Secure; HttpOnly; SameSite=Strict',
    )
    const { fetch, send } = fixture(upstream)
    const response = await send('/api/v1/auth/refresh', {
      method: 'POST',
      headers: {
        Origin: web,
        Authorization: 'Bearer synthetic',
        'Content-Type': 'application/json',
        Cookie:
          '__Host-identity-refresh=synthetic; unrelated=synthetic; __Host-identity-csrf=synthetic',
        'X-CSRF-Token': 'synthetic-csrf',
        'X-Forwarded-Host': 'foreign.example.test',
      },
      body: '{}',
    })

    const [target, init] = fetch.mock.calls[0]
    expect(String(target)).toBe(`${api}/api/v1/auth/refresh`)
    expect(init).toMatchObject({
      method: 'POST',
      redirect: 'manual',
      cache: 'no-store',
      signal: expect.any(AbortSignal),
    })
    expect(Object.fromEntries(new Headers(init?.headers))).toEqual({
      origin: web,
      authorization: 'Bearer synthetic',
      'content-type': 'application/json',
      cookie: '__Host-identity-refresh=synthetic; __Host-identity-csrf=synthetic',
      'x-csrf-token': 'synthetic-csrf',
    })
    expect(await new Response(init?.body).text()).toBe('{}')
    expect(response.headers.getSetCookie()).toEqual([csrf, refresh])
    expect(response.headers.get('x-csrf-token')).toBe('synthetic-csrf')
    expect(response.headers.get('cache-control')).toBe('no-store')
    expect(await response.json()).toEqual({ accessToken: 'synthetic' })
  })

  it('keeps the anonymous CSRF bootstrap and logout cookie clearing', async () => {
    const anonymous = fixture(
      Response.json(
        { status: 401 },
        {
          status: 401,
          headers: { 'Set-Cookie': csrf, 'X-CSRF-Token': 'synthetic-csrf' },
        },
      ),
    )
    const response = await anonymous.send('/api/v1/auth/me')
    expect(response.status).toBe(401)
    expect(response.headers.getSetCookie()).toEqual([csrf])
    expect(response.headers.get('x-csrf-token')).toBe('synthetic-csrf')

    const clear = `${refresh.replace('=synthetic', '=')}; Max-Age=0`
    const logout = fixture(new Response(null, { status: 204, headers: { 'Set-Cookie': clear } }))
    const signedOut = await logout.send('/api/v1/auth/logout', {
      method: 'POST',
      headers: { Origin: web, 'X-CSRF-Token': 'synthetic-csrf' },
    })
    expect(signedOut.status).toBe(204)
    expect(signedOut.headers.getSetCookie()).toEqual([clear])
  })

  it('preserves patient query parameters without forwarding cookies or exposing CORS', async () => {
    const { fetch, send } = fixture(
      Response.json([], {
        headers: {
          'Set-Cookie': csrf,
          'Access-Control-Allow-Origin': '*',
          'X-CSRF-Token': 'synthetic-csrf',
        },
      }),
    )
    const query = '?q=Synthetic+Patient&status=ACTIVE&status=INACTIVE'
    const response = await send(`/api/v1/patients${query}`, {
      headers: { Authorization: 'Bearer synthetic', Cookie: '__Host-identity-csrf=synthetic' },
    })
    expect(String(fetch.mock.calls[0][0])).toBe(`${api}/api/v1/patients${query}`)
    expect(Object.fromEntries(new Headers(fetch.mock.calls[0][1]?.headers))).toEqual({
      authorization: 'Bearer synthetic',
    })
    expect(response.headers.getSetCookie()).toEqual([])
    expect(response.headers.has('Access-Control-Allow-Origin')).toBe(false)
    expect(response.headers.has('X-CSRF-Token')).toBe(false)
  })

  it('forwards binary Consultation gRPC-Web requests and responses without JSON conversion', async () => {
    const requestBytes = new Uint8Array([0, 0, 0, 0, 2, 8, 1])
    const responseBytes = grpcFrame(0, new Uint8Array([10, 1, 65]))
    const { fetch, send } = fixture(
      new Response(responseBytes, {
        headers: { 'Content-Type': 'application/grpc-web+proto' },
      }),
    )
    const response = await send(
      '/grpc/consultation/alergoassist.consultation.v1.ConsultationApi/CreateDraft',
      {
        method: 'POST',
        headers: {
          Origin: web,
          Authorization: 'Bearer synthetic',
          Accept: 'application/grpc-web+proto',
          'Content-Type': 'application/grpc-web+proto',
          'X-Grpc-Web': '1',
          'Grpc-Timeout': '10S',
          'X-Correlation-ID': 'correlation-synthetic',
        },
        body: requestBytes,
      },
    )

    expect(response.status).toBe(200)
    expect(response.headers.get('content-type')).toBe('application/grpc-web+proto')
    expect(new Uint8Array(await response.arrayBuffer())).toEqual(responseBytes)
    const [target, init] = fetch.mock.calls[0]
    expect(String(target)).toBe(
      `${api}/grpc/consultation/alergoassist.consultation.v1.ConsultationApi/CreateDraft`,
    )
    expect(new Uint8Array(await new Response(init?.body).arrayBuffer())).toEqual(requestBytes)
    expect(Object.fromEntries(new Headers(init?.headers))).toMatchObject({
      authorization: 'Bearer synthetic',
      accept: 'application/grpc-web+proto',
      'content-type': 'application/grpc-web+proto',
      'x-grpc-web': '1',
      'grpc-timeout': '10S',
      'x-correlation-id': 'correlation-synthetic',
    })
  })

  it('preserves gRPC-Web trailer frames for backend status errors', async () => {
    const body = grpcTrailer('7', 'permission denied')
    const { send } = fixture(
      new Response(body, {
        headers: { 'Content-Type': 'application/grpc-web+proto' },
      }),
    )
    const response = await send(
      '/grpc/consultation/alergoassist.consultation.v1.ConsultationApi/Get',
      {
        method: 'POST',
        headers: {
          Origin: web,
          Authorization: 'Bearer synthetic',
          Accept: 'application/grpc-web+proto',
          'Content-Type': 'application/grpc-web+proto',
        },
        body: new Uint8Array([0, 0, 0, 0, 0]),
      },
    )

    expect(response.status).toBe(200)
    expect(new Uint8Array(await response.arrayBuffer())).toEqual(body)
  })

  it('handles Consultation preflight without forwarding an arbitrary request', async () => {
    const { fetch, send } = fixture()
    const response = await send(
      '/grpc/consultation/alergoassist.consultation.v1.ConsultationApi/Get',
      {
        method: 'OPTIONS',
        headers: {
          Origin: web,
          'Access-Control-Request-Method': 'POST',
          'Access-Control-Request-Headers': 'authorization,content-type,x-grpc-web',
        },
      },
    )

    expect(response.status).toBe(204)
    expect(response.headers.get('access-control-allow-origin')).toBe(web)
    expect(response.headers.get('access-control-allow-methods')).toBe('POST, OPTIONS')
    expect(fetch).not.toHaveBeenCalled()
  })

  it('rejects non-binary Consultation requests and unauthorized paths', async () => {
    const { fetch, send } = fixture()
    expect(
      (
        await send('/grpc/consultation/alergoassist.consultation.v1.ConsultationApi/Get', {
          method: 'POST',
          headers: { Origin: web, 'Content-Type': 'application/json' },
          body: '{}',
        })
      ).status,
    ).toBe(415)
    expect((await send('/grpc/other/Service/Get', { method: 'POST' })).status).toBe(404)
    expect(
      (
        await send('/grpc/consultation/alergoassist.consultation.v1.ConsultationApi/Unknown', {
          method: 'POST',
          headers: { Origin: web },
        })
      ).status,
    ).toBe(404)
    expect(fetch).not.toHaveBeenCalled()
  })

  it('forwards an authenticated empty POST such as logout without requiring JSON', async () => {
    const upstream = new Response(null, { status: 204 })
    const { fetch, send } = fixture(upstream)
    const response = await send('/api/v1/auth/logout', {
      method: 'POST',
      headers: { Origin: web, Authorization: 'Bearer synthetic' },
    })

    expect(response.status).toBe(204)
    expect(fetch).toHaveBeenCalledOnce()
  })

  it('leaves role checks to the backend and preserves deny and throttle responses', async () => {
    const denied = fixture(Response.json({ status: 403 }, { status: 403 }))
    const response = await denied.send('/api/v1/users', {
      headers: { Authorization: 'Bearer synthetic-role' },
    })
    expect(response.status).toBe(403)
    expect(await response.json()).toEqual({ status: 403 })

    const throttled = fixture(
      Response.json({ status: 429 }, { status: 429, headers: { 'Retry-After': '10' } }),
    )
    expect((await throttled.send(patient)).headers.get('retry-after')).toBe('10')
  })

  it('keeps the encoding of streamed JSON', async () => {
    const compressed = new Blob(['[]']).stream().pipeThrough(new CompressionStream('gzip'))
    const bytes = await new Response(compressed).arrayBuffer()
    const { send } = fixture(
      new Response(bytes, {
        headers: { 'Content-Type': 'application/json', 'Content-Encoding': 'gzip' },
      }),
    )
    const response = await send('/api/v1/patients')
    expect(response.headers.get('content-encoding')).toBe('gzip')
    expect(await response.arrayBuffer()).toEqual(bytes)
  })

  it.each([
    ['GET', '/api'],
    ['GET', '/api/v1/internal/users'],
    ['GET', '/api/v1/admin'],
    ['GET', '/api/v1/actuator/health'],
    ['GET', '/api/v1/swagger-ui'],
    ['GET', '/api/v1/v3/api-docs'],
    ['GET', '/api/v1/patients/%2Finternal'],
    ['DELETE', patient],
    ['OPTIONS', '/api/v1/auth/login'],
  ])('does not forward %s %s', async (method, path) => {
    const { fetch, send } = fixture()
    expect((await send(path, { method })).status).toBe(404)
    expect(fetch).not.toHaveBeenCalled()
  })

  it('rejects requests from other origins, insecure host aliases and native transport', async () => {
    const { env, fetch, send } = fixture()
    const path = '/api/v1/auth/login'
    expect((await send(path, { method: 'POST' })).status).toBe(403)
    expect(
      (await send(path, { method: 'POST', headers: { Origin: 'https://foreign.example.test' } }))
        .status,
    ).toBe(403)
    expect(
      (
        await send(path, {
          method: 'POST',
          headers: { Origin: web, 'X-Identity-Client': 'native' },
        })
      ).status,
    ).toBe(403)
    expect(
      (await send('/api/v1/auth/me', { headers: { 'Sec-Fetch-Site': 'cross-site' } })).status,
    ).toBe(403)
    expect(
      (await onRequest({ env, request: new Request(`http://web.example.test${patient}`) })).status,
    ).toBe(404)
    expect(
      (await onRequest({ env, request: new Request(`https://alias.example.test${patient}`) }))
        .status,
    ).toBe(404)
    expect(fetch).not.toHaveBeenCalled()
  })

  it('rejects non-JSON writes and fails closed if the mTLS configuration is incomplete', async () => {
    const { env, fetch, send } = fixture()
    expect(
      (await send(patient, { method: 'PUT', body: 'plain', headers: { Origin: web } })).status,
    ).toBe(415)
    const request = new Request(`${web}${patient}`)
    for (const overrides of [
      { API_ORIGIN: 'http://api.example.test' },
      { API_ORIGIN: `${api}/alternate` },
      { API_MTLS: undefined },
    ]) {
      expect((await onRequest({ request, env: { ...env, ...overrides } })).status).toBe(503)
    }
    expect(fetch).not.toHaveBeenCalled()
    fetch.mockRejectedValueOnce(new Error('private error detail'))
    const unavailable = await send(patient)
    expect(unavailable.status).toBe(503)
    expect(await unavailable.json()).toEqual({ status: 503, title: 'API unavailable' })
  })

  it('rejects redirects and HTML and exposes only approved relative creation locations', async () => {
    const redirected = fixture(Response.redirect('https://foreign.example.test', 307))
    const rejected = await redirected.send(patient)
    expect(rejected.status).toBe(502)
    expect(rejected.headers.has('Location')).toBe(false)
    expect(redirected.fetch).toHaveBeenCalledTimes(1)
    const html = fixture(new Response('<html>', { headers: { 'Content-Type': 'text/html' } }))
    expect((await html.send(patient)).status).toBe(502)

    for (const [location, expected] of [
      [`${api}${patient}`, patient],
      ['https://foreign.example.test/resource', null],
      [null, null],
    ]) {
      const created = fixture(
        Response.json({}, { status: 201, headers: location ? { Location: location } : {} }),
      )
      const response = await created.send('/api/v1/patients', {
        method: 'POST',
        headers: { Origin: web },
      })
      expect(response.status).toBe(201)
      expect(response.headers.get('location')).toBe(expected)
    }
  })
})
