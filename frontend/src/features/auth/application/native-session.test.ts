import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { requestNativeApi } from '../../../shared/api/native-client'
import { IdentityError, type Access, type Profile } from '../data-access/identity-api'
import { NativeSession } from './native-session'

vi.mock('../../../shared/api/native-client', () => ({ requestNativeApi: vi.fn() }))

const profile: Profile = {
  id: 'fixture-user',
  firstName: 'Synthetic',
  lastName: 'User',
  username: 'fixture',
  email: 'fixture@example.invalid',
  authProvider: 'LOCAL',
  status: 'ACTIVE',
  roles: ['ADMIN'],
}
const credentials = { username: 'fixture', password: 'synthetic-input' }
const firstRefresh = 'A'.repeat(43)
const nextRefresh = 'B'.repeat(43)

function setup(initialRefresh: string | null = null) {
  const sessionExpiresAt = Date.now() + 60_000
  function tokens(refreshToken: string) {
    const access: Access = {
      token: 'fixture-access-' + refreshToken[0],
      expiresAt: Math.min(Date.now() + 10_000, sessionExpiresAt),
      sessionExpiresAt,
      claims: {
        sub: profile.id,
        sid: 'fixture-session',
        token_use: 'access',
        roles: profile.roles,
        permissions: ['USER_READ'],
      },
    }
    return { access, refreshToken }
  }

  let saved = initialRefresh ? { refreshToken: initialRefresh, sessionExpiresAt } : null
  const store = {
    read: vi.fn(async () => saved),
    write: vi.fn(async (next: NonNullable<typeof saved>) => {
      saved = next
    }),
    clear: vi.fn(async () => {
      saved = null
    }),
  }
  const api = {
    login: vi.fn(async () => tokens(firstRefresh)),
    refresh: vi.fn(async () => tokens(nextRefresh)),
    profile: vi.fn(async () => profile),
    logout: vi.fn(async () => {}),
  }
  const clearQueries = vi.fn()
  const session = new NativeSession(clearQueries, api, store)
  return { api, store, clearQueries, session, sessionExpiresAt, tokens }
}

describe('Android session', () => {
  beforeEach(() => {
    vi.useFakeTimers()
  })
  afterEach(() => {
    vi.clearAllTimers()
    vi.useRealTimers()
    vi.resetAllMocks()
  })

  it('starts signed out when no refresh record exists and publishes a verified login', async () => {
    const { api, session, store, sessionExpiresAt } = setup()
    await session.retry()
    expect(api.refresh).not.toHaveBeenCalled()
    expect(session.getSnapshot().status).toBe('signed-out')
    await session.signIn(credentials)
    expect(api.login).toHaveBeenCalledWith(credentials)
    expect(api.profile).toHaveBeenCalledWith('fixture-access-A')
    expect(store.write).toHaveBeenCalledExactlyOnceWith({
      refreshToken: firstRefresh,
      sessionExpiresAt,
    })
    expect(session.getSnapshot()).toEqual({
      status: 'authenticated',
      profile,
      roles: ['ADMIN'],
      permissions: ['USER_READ'],
      capabilities: { users: true, patients: false },
      ending: false,
    })
  })

  it('restores once, replaces the consumed refresh token and uses native bearer requests', async () => {
    const { api, session, store } = setup(firstRefresh)
    const restore = session.retry()
    expect(session.retry()).toBe(restore)
    await restore
    expect(api.refresh).toHaveBeenCalledExactlyOnceWith(firstRefresh)
    expect((await store.read())?.refreshToken).toBe(nextRefresh)
    vi.mocked(requestNativeApi).mockResolvedValue(new Response(null, { status: 200 }))
    await session.request('/api/v1/users')
    await session.request('/api/v1/patients')
    expect(requestNativeApi).toHaveBeenNthCalledWith(1, '/api/v1/users', {
      accessToken: 'fixture-access-B',
    })
    expect(requestNativeApi).toHaveBeenNthCalledWith(2, '/api/v1/patients', {
      accessToken: 'fixture-access-B',
    })
  })

  it('merges concurrent rejected reads into one rotation and does not replay writes', async () => {
    const { api, session } = setup()
    await session.retry()
    await session.signIn(credentials)
    vi.mocked(requestNativeApi).mockImplementation(
      async (_path, options) =>
        new Response(null, {
          status:
            options?.accessToken === 'fixture-access-A' || options?.method === 'PATCH' ? 401 : 200,
        }),
    )
    const reads = await Promise.all([
      session.request('/api/v1/users'),
      session.request('/api/v1/patients'),
    ])
    expect(reads.map((response) => response.status)).toEqual([200, 200])
    expect(api.refresh).toHaveBeenCalledExactlyOnceWith(firstRefresh)
    const changed = await session.request('/api/v1/patients/fixture/status', { method: 'PATCH' })
    expect(changed.status).toBe(401)
    expect(requestNativeApi).toHaveBeenCalledTimes(5)
    expect(api.refresh).toHaveBeenLastCalledWith(nextRefresh)
  })

  it('keeps the rotated credential when profile verification is temporarily unavailable', async () => {
    const { api, session, store } = setup(firstRefresh)
    api.profile.mockRejectedValueOnce(new IdentityError('unavailable'))
    await session.retry()
    expect(session.getSnapshot()).toEqual({ status: 'blocked', issue: 'unavailable' })
    expect((await store.read())?.refreshToken).toBe(nextRefresh)
    await session.retry()
    expect(api.refresh).toHaveBeenLastCalledWith(nextRefresh)
    expect(session.getSnapshot().status).toBe('authenticated')
  })

  it('erases an expired stored session without contacting Identity', async () => {
    const { api, session, store } = setup(firstRefresh)
    vi.setSystemTime(Date.now() + 60_000)
    await session.retry()
    expect(api.refresh).not.toHaveBeenCalled()
    expect(await store.read()).toBeNull()
    expect(session.getSnapshot()).toEqual({ status: 'signed-out', issue: 'expired' })
  })

  it('renews on schedule and erases a rejected refresh token and cached data', async () => {
    const { api, session, store, clearQueries } = setup(firstRefresh)
    await session.retry()
    api.refresh.mockRejectedValueOnce(new IdentityError('unauthorized'))
    await vi.advanceTimersByTimeAsync(9_000)
    expect(api.refresh).toHaveBeenLastCalledWith(nextRefresh)
    expect(await store.read()).toBeNull()
    expect(clearQueries).toHaveBeenCalledTimes(2)
    expect(session.getSnapshot()).toEqual({ status: 'signed-out', issue: 'expired' })
  })

  it('refuses a rotated token for a different session', async () => {
    const { api, session, store, tokens } = setup(firstRefresh)
    await session.retry()
    const unrelated = tokens(firstRefresh)
    unrelated.access.claims.sid = 'other-session'
    api.refresh.mockResolvedValueOnce(unrelated)
    await vi.advanceTimersByTimeAsync(9_000)
    expect(store.write).toHaveBeenCalledTimes(1)
    expect(await store.read()).toBeNull()
    expect(session.getSnapshot()).toEqual({ status: 'signed-out', issue: 'invalid' })
  })

  it('keeps the app signed out when secure persistence fails', async () => {
    const { api, session, store } = setup()
    await session.retry()
    store.write.mockRejectedValueOnce(new IdentityError('storage'))
    await session.signIn(credentials)
    expect(api.profile).not.toHaveBeenCalled()
    expect(await store.read()).toBeNull()
    expect(session.getSnapshot()).toEqual({ status: 'signed-out', issue: 'storage' })
  })

  it('erases local data before server logout even if the network fails', async () => {
    const { api, session, store, clearQueries } = setup(firstRefresh)
    await session.retry()
    api.logout.mockImplementationOnce(async () => {
      expect(await store.read()).toBeNull()
      throw new IdentityError('unavailable')
    })
    await session.signOut()
    expect(api.logout).toHaveBeenCalledExactlyOnceWith('fixture-access-B')
    expect(store.clear.mock.invocationCallOrder[0]).toBeLessThan(
      api.logout.mock.invocationCallOrder[0],
    )
    expect(await store.read()).toBeNull()
    expect(clearQueries).toHaveBeenCalledTimes(2)
    expect(session.getSnapshot()).toEqual({ status: 'signed-out', issue: 'logout-unconfirmed' })
  })

  it('uses an expired bearer’s refresh only for logout and never persists its replacement', async () => {
    const { api, session, store } = setup()
    await session.retry()
    await session.signIn(credentials)
    vi.setSystemTime(Date.now() + 11_000)
    await session.signOut()
    expect(api.refresh).toHaveBeenCalledExactlyOnceWith(firstRefresh)
    expect(api.logout).toHaveBeenCalledExactlyOnceWith('fixture-access-B')
    expect(store.write).toHaveBeenCalledTimes(1)
    expect(await store.read()).toBeNull()
    expect(session.getSnapshot()).toEqual({ status: 'signed-out' })
  })

  it('clears any rotation that finishes after the account was invalidated', async () => {
    const { api, session, store, tokens } = setup(firstRefresh)
    let finishRotation!: (value: ReturnType<typeof tokens>) => void
    const rotation = new Promise<ReturnType<typeof tokens>>((resolve) => {
      finishRotation = resolve
    })
    api.refresh.mockReturnValueOnce(rotation)
    const restore = session.retry()
    await Promise.resolve()
    await Promise.resolve()
    expect(api.refresh).toHaveBeenCalledTimes(1)
    session.endChangedSession()
    finishRotation(tokens(nextRefresh))
    await restore
    await vi.advanceTimersByTimeAsync(0)
    expect(api.profile).not.toHaveBeenCalled()
    expect(await store.read()).toBeNull()
    expect(session.getSnapshot()).toEqual({ status: 'signed-out', issue: 'account-changed' })
  })
})
