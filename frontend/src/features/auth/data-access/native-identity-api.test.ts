import { Capacitor, CapacitorHttp } from '@capacitor/core'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { requestNativeApi } from '../../../shared/api/native-client'
import { nativeIdentityApi } from './native-identity-api'

vi.mock('@capacitor/core', () => ({
  Capacitor: { getPlatform: vi.fn() },
  CapacitorHttp: { request: vi.fn() },
}))

const accessToken = [
  'fixture',
  btoa(
    JSON.stringify({
      sub: 'fixture-user',
      sid: 'fixture-session',
      token_use: 'access',
      roles: [],
      permissions: [],
    }),
  ),
  'signature',
].join('.')
const tokens = {
  accessToken,
  refreshToken: 'R'.repeat(43),
  tokenType: 'Bearer',
  accessExpiresAt: '2099-01-01T00:05:00Z',
  sessionExpiresAt: '2099-01-01T01:00:00Z',
}

describe('native API transport', () => {
  beforeEach(() => {
    vi.mocked(Capacitor.getPlatform).mockReturnValue('android')
    vi.stubEnv('MODE', 'mobile-local')
    vi.stubEnv('VITE_NATIVE_IDENTITY_URL', 'http://10.0.2.2:8081')
    vi.stubEnv('VITE_NATIVE_PATIENT_URL', 'http://10.0.2.2:8082')
    vi.stubEnv('VITE_NATIVE_CONSULTATION_GRPC_WEB_URL', 'http://10.0.2.2:8085')
    vi.mocked(CapacitorHttp.request).mockResolvedValue({
      status: 200,
      data: tokens,
      headers: { 'Content-Type': 'application/json' },
      url: '',
    })
  })

  afterEach(() => {
    vi.resetAllMocks()
    vi.unstubAllEnvs()
  })

  it('uses only native authentication headers and sends the refresh token in JSON', async () => {
    const credentials = { username: 'fixture', password: 'synthetic-input' }
    await expect(nativeIdentityApi.login(credentials)).resolves.toMatchObject({
      access: { token: accessToken },
      refreshToken: tokens.refreshToken,
    })
    await nativeIdentityApi.refresh(tokens.refreshToken)
    const call = vi.mocked(CapacitorHttp.request)
    const request = {
      method: 'POST',
      headers: {
        Accept: 'application/json, application/problem+json',
        'Cache-Control': 'no-store',
        'X-Identity-Client': 'native',
        'Content-Type': 'application/json',
      },
      connectTimeout: 10_000,
      readTimeout: 10_000,
      disableRedirects: true,
      responseType: 'text',
    }
    expect(call).toHaveBeenNthCalledWith(1, {
      ...request,
      url: 'http://10.0.2.2:8081/api/v1/auth/login',
      data: credentials,
    })
    expect(call).toHaveBeenNthCalledWith(2, {
      ...request,
      url: 'http://10.0.2.2:8081/api/v1/auth/refresh',
      data: { refreshToken: tokens.refreshToken },
    })
  })

  it('uses a bearer on logout and discards browser authentication response headers', async () => {
    vi.mocked(CapacitorHttp.request).mockResolvedValue({
      status: 204,
      data: '',
      headers: { 'Set-Cookie': 'fixture-cookie', 'X-CSRF-Token': 'fixture-csrf' },
      url: '',
    })
    await nativeIdentityApi.logout(accessToken)
    const response = await requestNativeApi('/api/v1/auth/logout', {
      method: 'POST',
      accessToken,
      csrfToken: 'unused',
    })
    expect(CapacitorHttp.request).toHaveBeenLastCalledWith(
      expect.objectContaining({
        headers: {
          Accept: 'application/json, application/problem+json',
          'Cache-Control': 'no-store',
          'X-Identity-Client': 'native',
          Authorization: `Bearer ${accessToken}`,
        },
      }),
    )
    expect(response.body).toBeNull()
    expect(response.headers.get('Set-Cookie')).toBeNull()
    expect(response.headers.get('X-CSRF-Token')).toBeNull()
  })

  it('routes user and patient requests to their own origin and allows authorized PATCH requests', async () => {
    const id = '00000000-0000-4000-8000-000000000001'
    await requestNativeApi('/api/v1/users?page=1', { accessToken })
    await requestNativeApi(`/api/v1/patients/${id}/status`, {
      method: 'PATCH',
      accessToken,
      json: { status: 'ACTIVE' },
    })
    const calls = vi.mocked(CapacitorHttp.request).mock.calls
    expect(calls[0][0].url).toBe('http://10.0.2.2:8081/api/v1/users?page=1')
    expect(calls[1][0]).toMatchObject({
      url: `http://10.0.2.2:8082/api/v1/patients/${id}/status`,
      method: 'PATCH',
      headers: { Authorization: `Bearer ${accessToken}` },
    })
    expect(calls[1][0].headers).not.toHaveProperty('X-Identity-Client')
  })

  it('rejects auth token shape and maps the Identity authentication rejection', async () => {
    vi.mocked(CapacitorHttp.request)
      .mockResolvedValueOnce({
        status: 200,
        data: { ...tokens, refreshToken: '' },
        headers: {},
        url: '',
      })
      .mockResolvedValueOnce({
        status: 401,
        data: {},
        headers: {},
        url: '',
      })
    await expect(nativeIdentityApi.refresh(tokens.refreshToken)).rejects.toMatchObject({
      issue: 'invalid',
    })
    await expect(nativeIdentityApi.refresh(tokens.refreshToken)).rejects.toMatchObject({
      issue: 'unauthorized',
    })
  })

  it('rejects out-of-contract paths, untrusted HTTP destinations and HTTPS endpoints with credentials', async () => {
    await expect(requestNativeApi('/internal/v1/users')).rejects.toThrow('Invalid API route')
    await expect(requestNativeApi('//external.invalid/api/v1/users')).rejects.toThrow(
      'Invalid API route',
    )
    vi.stubEnv('MODE', 'production')
    await expect(requestNativeApi('/api/v1/users')).rejects.toThrow('HTTPS is required')
    vi.stubEnv('VITE_NATIVE_IDENTITY_URL', 'https://fixture@example.invalid')
    await expect(requestNativeApi('/api/v1/users')).rejects.toThrow('Invalid native API endpoint')
    vi.stubEnv('MODE', 'mobile-local')
    vi.stubEnv('VITE_NATIVE_IDENTITY_URL', 'http://fixture.invalid:8081')
    await expect(requestNativeApi('/api/v1/users')).rejects.toThrow('HTTPS is required')
    expect(CapacitorHttp.request).not.toHaveBeenCalled()
  })

  it('rejects redirects and lets an aborted request fail before reaching the native bridge', async () => {
    vi.mocked(CapacitorHttp.request).mockResolvedValueOnce({
      status: 302,
      data: '',
      headers: {},
      url: '',
    })
    await expect(requestNativeApi('/api/v1/users')).rejects.toThrow('Unexpected API redirect')
    const controller = new AbortController()
    controller.abort()
    await expect(
      requestNativeApi('/api/v1/users', { signal: controller.signal }),
    ).rejects.toMatchObject({ name: 'AbortError' })
    expect(CapacitorHttp.request).toHaveBeenCalledTimes(1)
  })

  it('sends native gRPC-Web with binary headers without relying on AbortSignal static helpers', async () => {
    vi.mocked(CapacitorHttp.request).mockResolvedValueOnce({
      status: 200,
      data: 'AP8B',
      headers: { 'Content-Type': 'application/grpc-web+proto' },
      url: '',
    })
    const response = await requestNativeApi('/grpc/consultation/alergoassist.consultation.v1.ConsultationApi/CreateDraft', {
      method: 'POST',
      body: new Uint8Array([0, 1, 2]),
      accessToken,
      accept: 'application/grpc-web+proto',
      contentType: 'application/grpc-web+proto',
      headers: {
        'x-grpc-web': '1',
        'grpc-timeout': '10S',
        'x-correlation-id': 'fixture-correlation-id',
      },
    })

    const call = vi.mocked(CapacitorHttp.request).mock.lastCall?.[0]
    expect(call).toMatchObject({
      url: 'http://10.0.2.2:8085/grpc/consultation/alergoassist.consultation.v1.ConsultationApi/CreateDraft',
      method: 'POST',
      data: 'AAEC',
      dataType: 'file',
      responseType: 'arraybuffer',
    })
    const headers = new Headers(call?.headers)
    expect(headers.get('Authorization')).toBe(`Bearer ${accessToken}`)
    expect(headers.get('Content-Type')).toBe('application/grpc-web+proto')
    expect(headers.get('x-grpc-web')).toBe('1')
    expect(headers.get('grpc-timeout')).toBe('10S')
    expect(new Uint8Array(await response.arrayBuffer())).toEqual(new Uint8Array([0, 255, 1]))
  })
})
