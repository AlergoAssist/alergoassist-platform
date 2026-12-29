import { invoke, isTauri } from '@tauri-apps/api/core'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import type { RefreshCredential } from '../features/auth/data-access/native-refresh-store'
import { createDesktopSession } from './desktop'

vi.mock('@tauri-apps/api/core', () => ({ invoke: vi.fn(), isTauri: vi.fn() }))

const profile = {
  id: 'desktop-fixture',
  firstName: 'Synthetic',
  lastName: 'User',
  username: 'fixture',
  email: 'fixture@example.invalid',
  authProvider: 'LOCAL',
  status: 'ACTIVE',
  roles: ['ASSISTANT'],
}
const accessToken = `fixture.${btoa(
  JSON.stringify({
    sub: profile.id,
    sid: 'desktop-fixture-session',
    token_use: 'access',
    roles: profile.roles,
    permissions: ['PATIENT_READ'],
  }),
)}.fixture`
const firstRefresh = 'A'.repeat(43)
const rotatedRefresh = 'B'.repeat(43)

function fixture() {
  const sessionExpiresAt = Date.now() + 60_000
  let saved: RefreshCredential | null = null
  const send = vi.fn(async (request: { path: string }) => {
    const paths = {
      '/api/v1/auth/login': firstRefresh,
      '/api/v1/auth/refresh': rotatedRefresh,
    } as Record<string, string | undefined>
    const refreshToken = paths[request.path]
    if (refreshToken) {
      return {
        status: 200,
        contentType: 'application/json',
        body: JSON.stringify({
          accessToken,
          refreshToken,
          tokenType: 'Bearer',
          accessExpiresAt: new Date(Date.now() + 15_000).toISOString(),
          sessionExpiresAt: new Date(sessionExpiresAt).toISOString(),
        }),
      }
    }
    if (request.path === '/api/v1/auth/me') {
      return { status: 200, contentType: 'application/json', body: JSON.stringify(profile) }
    }
    if (request.path === '/api/v1/auth/logout') {
      expect(saved).toBeNull()
      return { status: 204, contentType: null, body: null }
    }
    return { status: 200, contentType: 'application/json', body: '[]' }
  })
  const store = vi.fn((credential: RefreshCredential) => {
    saved = credential
  })
  vi.mocked(invoke).mockImplementation(async (command, args) => {
    const input = args as { request: Parameters<typeof send>[0]; credential: RefreshCredential }
    switch (command) {
      case 'read_refresh':
        return saved
      case 'write_refresh':
        return store(input.credential)
      case 'clear_refresh':
        saved = null
        return
      case 'request_api':
        return send(input.request)
      case 'request_grpc_web':
        return {
          status: 200,
          contentType: 'application/grpc-web+proto',
          headers: {},
          body: [],
        }
      default:
        throw new Error('Unexpected bridge command')
    }
  })
  return { send, store, sessionExpiresAt, saved: () => saved }
}

describe('Windows desktop session', () => {
  beforeEach(() => {
    vi.useFakeTimers()
    vi.mocked(isTauri).mockReturnValue(true)
  })

  afterEach(() => {
    vi.clearAllTimers()
    vi.useRealTimers()
    vi.resetAllMocks()
  })

  it('logs in, restores through rotation, preserves permissions and clears before logout', async () => {
    const { send, saved, sessionExpiresAt } = fixture()
    const clearQueries = vi.fn()
    const initial = createDesktopSession(clearQueries)
    await initial.retry()
    expect(initial.getSnapshot().status).toBe('signed-out')
    await initial.signIn({ username: 'fixture', password: 'synthetic-input' })
    expect(saved()).toEqual({ refreshToken: firstRefresh, sessionExpiresAt })

    const reopened = createDesktopSession(clearQueries)
    await Promise.all([reopened.retry(), reopened.retry()])
    expect(send.mock.calls.filter(([request]) => request.path.endsWith('/refresh'))).toHaveLength(1)
    expect(saved()).toEqual({ refreshToken: rotatedRefresh, sessionExpiresAt })
    expect(reopened.getSnapshot()).toMatchObject({
      status: 'authenticated',
      capabilities: { users: false, patients: true },
    })
    expect((await reopened.request('/api/v1/patients')).status).toBe(200)
    expect(send).toHaveBeenLastCalledWith(expect.objectContaining({ accessToken }))
    await reopened.signOut()
    expect(reopened.getSnapshot().status).toBe('signed-out')
    expect(saved()).toBeNull()
  })

  it('blocks invalid and aborted routes before invoking the API bridge', async () => {
    const { send } = fixture()
    const session = createDesktopSession(vi.fn())
    await session.retry()
    await session.signIn({ username: 'fixture', password: 'synthetic-input' })
    send.mockClear()
    await expect(session.request('/actuator/health')).rejects.toThrow('Invalid API route')
    await expect(
      session.request('/api/v1/patients', { signal: AbortSignal.abort() }),
    ).rejects.toMatchObject({ name: 'AbortError' })
    expect(send).not.toHaveBeenCalled()
  })

  it('sends consultation gRPC-Web bytes through the Rust bridge with the bearer token', async () => {
    fixture()
    const session = createDesktopSession(vi.fn())
    await session.retry()
    await session.signIn({ username: 'fixture', password: 'synthetic-input' })

    await session.grpcRequest(
      '/grpc/consultation/alergoassist.consultation.v1.ConsultationApi/CreateDraft',
      new Uint8Array([0, 1, 2]),
    )

    expect(invoke).toHaveBeenCalledWith('request_grpc_web', {
      request: expect.objectContaining({
        method: 'POST',
        path: '/grpc/consultation/alergoassist.consultation.v1.ConsultationApi/CreateDraft',
        body: [0, 1, 2],
        accessToken,
      }),
    })
  })

  it('fails closed when the Windows vault cannot persist the refresh credential', async () => {
    const { store, saved } = fixture()
    store.mockImplementationOnce(() => {
      throw new Error('fixture vault failure')
    })
    const session = createDesktopSession(vi.fn())
    await session.retry()
    await session.signIn({ username: 'fixture', password: 'synthetic-input' })
    expect(session.getSnapshot()).toEqual({ status: 'signed-out', issue: 'storage' })
    expect(saved()).toBeNull()
  })

  it('requires the Tauri runtime', () => {
    vi.mocked(isTauri).mockReturnValue(false)
    expect(() => createDesktopSession(vi.fn())).toThrow('requires the Tauri application')
    expect(invoke).not.toHaveBeenCalled()
  })
})
