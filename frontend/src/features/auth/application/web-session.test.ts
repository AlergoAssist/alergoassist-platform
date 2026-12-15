import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { IdentityError, type Access, type Profile } from '../data-access/identity-api'
import { WebSession } from './web-session'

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

function access(): Access {
  return {
    token: 'fixture-bearer',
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

function setup() {
  const api = {
    csrf: vi.fn(async () => 'fixture-csrf'),
    login: vi.fn(async () => access()),
    refresh: vi.fn(async () => access()),
    profile: vi.fn(async () => profile),
    logout: vi.fn(async () => {}),
  }
  const clear = vi.fn()
  return { api, clear, session: new WebSession(clear, api) }
}

describe('web session', () => {
  beforeEach(() => {
    vi.useFakeTimers()
  })
  afterEach(() => {
    vi.unstubAllGlobals()
    vi.clearAllTimers()
    vi.useRealTimers()
  })

  it('deduplicates restoration and keeps only the verified profile in public state', async () => {
    const { session, api } = setup()
    const first = session.retry()
    expect(session.retry()).toBe(first)
    await first
    expect(api.refresh).toHaveBeenCalledTimes(1)
    expect(api.profile).toHaveBeenCalledWith('fixture-bearer')
    expect(session.getSnapshot()).toEqual({
      status: 'authenticated',
      profile,
      capabilities: { users: true, patients: false },
      roles: ['ADMIN'],
      permissions: ['USER_READ'],
      ending: false,
    })
  })

  it('renews a rejected authenticated read once', async () => {
    const { session, api } = setup()
    await session.retry()
    const send = vi
      .fn()
      .mockResolvedValueOnce(new Response(null, { status: 401 }))
      .mockResolvedValueOnce(new Response(null, { status: 200 }))
    vi.stubGlobal('fetch', send)
    const response = await session.request('/api/v1/users')
    expect(response.status).toBe(200)
    expect(send).toHaveBeenCalledTimes(2)
    expect(api.refresh).toHaveBeenCalledTimes(2)
  })

  it('sends gRPC-Web calls as POST requests through the configured route', async () => {
    const { session } = setup()
    await session.retry()
    const send = vi.fn().mockResolvedValue(new Response(new Uint8Array(), { status: 200 }))
    vi.stubGlobal('fetch', send)

    await session.grpcRequest('/grpc/consultation/test/CreateDraft', new Uint8Array([1]))

    expect(send).toHaveBeenCalledWith(
      '/grpc/consultation/test/CreateDraft',
      expect.objectContaining({ method: 'POST' }),
    )
  })

  it('clears cached data when the effective permissions change in the same session', async () => {
    const { api, clear, session } = setup()
    await session.retry()
    const narrowed = access()
    narrowed.claims.permissions = []
    api.refresh.mockResolvedValueOnce(narrowed)
    await vi.advanceTimersByTimeAsync(9_000)
    expect(clear).toHaveBeenCalledTimes(2)
    expect(session.getSnapshot()).toMatchObject({
      status: 'authenticated',
      permissions: [],
      capabilities: { users: false, patients: false },
    })
  })

  it('renews a rejected mutation without replaying the write', async () => {
    const { session, api } = setup()
    await session.retry()
    const send = vi.fn().mockResolvedValue(new Response(null, { status: 401 }))
    vi.stubGlobal('fetch', send)
    expect((await session.request('/api/v1/users', { method: 'POST', json: {} })).status).toBe(401)
    expect(send).toHaveBeenCalledTimes(1)
    expect(api.refresh).toHaveBeenCalledTimes(2)
  })

  it('keeps the session on the own-password endpoint credential rejection', async () => {
    const { session, api } = setup()
    await session.retry()
    const send = vi.fn().mockResolvedValue(new Response(null, { status: 401 }))
    vi.stubGlobal('fetch', send)
    expect(
      (await session.request('/api/v1/users/me/password', { method: 'PUT', json: {} })).status,
    ).toBe(401)
    expect(api.refresh).toHaveBeenCalledTimes(1)
    expect(session.getSnapshot().status).toBe('authenticated')
  })

  it('updates only the signed-in profile without altering its authorization', async () => {
    const { session } = setup()
    await session.retry()
    session.updateOwnProfile({ ...profile, id: 'other-user', firstName: 'Ignored' })
    expect(session.getSnapshot()).toMatchObject({ profile: { firstName: profile.firstName } })
    session.updateOwnProfile({ ...profile, firstName: 'Updated' })
    expect(session.getSnapshot()).toMatchObject({
      profile: { firstName: 'Updated', roles: ['ADMIN'] },
      permissions: ['USER_READ'],
    })
  })

  it('renews on the timer, then invalidates the session and clears cached data', async () => {
    const { session, api, clear } = setup()
    await session.retry()
    await vi.advanceTimersByTimeAsync(9_000)
    expect(api.refresh).toHaveBeenCalledTimes(2)
    await session.signOut()
    expect(api.logout).toHaveBeenCalledWith('fixture-bearer', 'fixture-csrf')
    expect(clear).toHaveBeenCalledTimes(2)
    expect(session.getSnapshot()).toEqual({ status: 'signed-out' })
    await vi.advanceTimersByTimeAsync(90_000)
    expect(api.refresh).toHaveBeenCalledTimes(2)
  })

  it('reports a rejected renewal without looping', async () => {
    const { session, api } = setup()
    await session.retry()
    api.refresh.mockRejectedValueOnce(new IdentityError('forbidden'))
    await vi.advanceTimersByTimeAsync(90_000)
    expect(api.refresh).toHaveBeenCalledTimes(2)
    expect(session.getSnapshot()).toEqual({ status: 'blocked', issue: 'forbidden' })
  })

  it('does not treat unavailable Identity as a signed-out response', async () => {
    const { session, api } = setup()
    api.csrf.mockRejectedValueOnce(new IdentityError('unavailable'))
    await session.retry()
    expect(session.getSnapshot()).toEqual({ status: 'blocked', issue: 'unavailable' })
    expect(api.refresh).not.toHaveBeenCalled()
    await session.retry()
    expect(session.getSnapshot().status).toBe('authenticated')
  })

  it('clears local access if server-side logout cannot be confirmed', async () => {
    const { session, api } = setup()
    await session.retry()
    api.logout.mockRejectedValueOnce(new IdentityError('unavailable'))
    await session.signOut()
    expect(session.getSnapshot()).toEqual({ status: 'signed-out', issue: 'logout-unconfirmed' })
  })
})
