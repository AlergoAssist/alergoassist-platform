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
      ending: false,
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
