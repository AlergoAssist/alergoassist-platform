import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import type { Access, Profile } from '../data-access/identity-api'

const bearerApi = vi.hoisted(() => ({
  login: vi.fn(),
  refresh: vi.fn(),
  profile: vi.fn(),
  logout: vi.fn(),
}))

vi.mock('../data-access/identity-api', async () => {
  const actual = await vi.importActual<typeof import('../data-access/identity-api')>('../data-access/identity-api')
  return { ...actual, webBearerIdentityApi: bearerApi }
})

let WebSession: typeof import('./web-session').WebSession

const profile: Profile = {
  id: 'fictional-user',
  firstName: 'Fictional',
  lastName: 'Staff',
  username: 'fictional',
  email: 'fictional@example.invalid',
  authProvider: 'LOCAL',
  status: 'ACTIVE',
  roles: ['ADMIN'],
}

function access(token: string, refreshToken: string): Access & { refreshToken: string } {
  return {
    token,
    refreshToken,
    expiresAt: Date.now() + 10_000,
    sessionExpiresAt: Date.now() + 60_000,
    claims: {
      sub: profile.id,
      sid: 'fixture-session',
      token_use: 'access',
      roles: profile.roles,
      permissions: ['USER_READ'],
    },
  }
}

describe('WebSession with S3/API Gateway Bearer authentication', () => {
  beforeEach(async () => {
    vi.useFakeTimers()
    vi.stubEnv('VITE_WEB_API_ORIGIN', 'https://api.example.test')
    WebSession = (await import('./web-session')).WebSession
    bearerApi.login.mockResolvedValue({ access: access('access-1', 'refresh-1'), refreshToken: 'refresh-1' })
    bearerApi.refresh.mockResolvedValue({ access: access('access-2', 'refresh-2'), refreshToken: 'refresh-2' })
    bearerApi.profile.mockResolvedValue(profile)
    bearerApi.logout.mockResolvedValue(undefined)
    vi.stubGlobal('fetch', vi.fn(async () => new Response(null, { status: 200 })))
  })

  afterEach(() => {
    vi.unstubAllGlobals()
    vi.unstubAllEnvs()
    vi.clearAllTimers()
    vi.useRealTimers()
  })

  it('logs in, sends authenticated requests, rotates the in-memory refresh token and logs out', async () => {
    const session = new WebSession(vi.fn())

    await session.retry()
    await session.signIn({ username: 'fictional', password: 'not-a-secret' })
    expect(session.getSnapshot().status).toBe('authenticated')
    expect(bearerApi.login).toHaveBeenCalledOnce()
    expect(bearerApi.profile).toHaveBeenCalledWith('access-1')

    await session.request('/api/v1/users')
    const requestOptions = vi.mocked(fetch).mock.calls[0]?.[1]
    expect(vi.mocked(fetch)).toHaveBeenCalledWith(
      'https://api.example.test/api/v1/users',
      expect.objectContaining({ headers: expect.any(Headers), credentials: 'omit', mode: 'cors' }),
    )
    expect(new Headers(requestOptions?.headers).get('Authorization')).toBe('Bearer access-1')

    await vi.advanceTimersByTimeAsync(9_000)
    expect(bearerApi.refresh).toHaveBeenCalledWith('refresh-1')
    await session.signOut()
    expect(bearerApi.logout).toHaveBeenCalledWith('access-2')
    expect(session.getSnapshot()).toEqual({ status: 'signed-out' })
  })

  it('does not restore a session after reload because web tokens are memory-only', async () => {
    const first = new WebSession(vi.fn())
    await first.retry()
    await first.signIn({ username: 'fictional', password: 'not-a-secret' })

    bearerApi.refresh.mockClear()
    const reloaded = new WebSession(vi.fn())
    await reloaded.retry()

    expect(reloaded.getSnapshot()).toEqual({ status: 'signed-out' })
    expect(bearerApi.refresh).not.toHaveBeenCalled()
  })
})
