import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { identityPaths, webBearerIdentityApi } from './identity-api'

const request = vi.hoisted(() => vi.fn())
vi.mock('../../../shared/api/client', () => ({ requestApi: request }))

const accessToken = (subject = 'fictional-user', session = 'fixture-session') => {
  const encode = (value: unknown) => btoa(JSON.stringify(value)).replaceAll('+', '-').replaceAll('/', '_').replace(/=+$/, '')
  return `${encode({ alg: 'none', typ: 'JWT' })}.${encode({
    sub: subject,
    sid: session,
    token_use: 'access',
    roles: ['ADMIN'],
    permissions: ['USER_READ'],
  })}.signature`
}

const tokenResponse = (token: string, refreshToken = 'R'.repeat(43)) => new Response(JSON.stringify({
  accessToken: token,
  refreshToken,
  tokenType: 'Bearer',
  accessExpiresAt: '2030-01-01T00:00:00.000Z',
  sessionExpiresAt: '2030-01-02T00:00:00.000Z',
}), { status: 200 })

describe('webBearerIdentityApi', () => {
  beforeEach(() => request.mockReset())
  afterEach(() => vi.restoreAllMocks())

  it('logs in and refreshes with the web Bearer marker while returning the rotated token', async () => {
    const first = accessToken()
    const rotated = accessToken('fictional-user', 'rotated-session')
    request
      .mockResolvedValueOnce(tokenResponse(first))
      .mockResolvedValueOnce(tokenResponse(rotated, 'S'.repeat(43)))

    const credentials = { username: 'fictional', password: 'not-a-secret' }
    const loggedIn = await webBearerIdentityApi.login(credentials)
    const refreshed = await webBearerIdentityApi.refresh(loggedIn.refreshToken)

    expect(loggedIn.refreshToken).toBe('R'.repeat(43))
    expect(refreshed.refreshToken).toBe('S'.repeat(43))
    expect(request).toHaveBeenNthCalledWith(1, identityPaths.login, {
      method: 'POST',
      json: credentials,
      headers: { 'X-Alergoassist-Web-Bearer': '1' },
    })
    expect(request).toHaveBeenNthCalledWith(2, identityPaths.refresh, {
      method: 'POST',
      json: { refreshToken: 'R'.repeat(43) },
      headers: { 'X-Alergoassist-Web-Bearer': '1' },
    })
  })

  it('uses the access token for authenticated profile and logout requests', async () => {
    const token = accessToken()
    request
      .mockResolvedValueOnce(new Response(JSON.stringify({
        id: 'fictional-user',
        firstName: 'Fictional',
        lastName: 'Staff',
        username: 'fictional',
        email: 'fictional@example.invalid',
        authProvider: 'LOCAL',
        status: 'ACTIVE',
        roles: ['ADMIN'],
      }), { status: 200 }))
      .mockResolvedValueOnce(new Response(null, { status: 204 }))

    await webBearerIdentityApi.profile(token)
    await webBearerIdentityApi.logout(token)

    expect(request).toHaveBeenNthCalledWith(1, identityPaths.me, {
      accessToken: token,
      headers: { 'X-Alergoassist-Web-Bearer': '1' },
    })
    expect(request).toHaveBeenNthCalledWith(2, identityPaths.logout, {
      method: 'POST',
      accessToken: token,
      headers: { 'X-Alergoassist-Web-Bearer': '1' },
    })
  })
})
