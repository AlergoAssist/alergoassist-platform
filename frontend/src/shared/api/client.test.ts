import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { requestApi } from './client'

describe('API client transport', () => {
  const send = vi.fn<typeof fetch>()

  beforeEach(() => {
    send.mockReset()
    vi.stubGlobal('fetch', send)
  })

  afterEach(() => {
    vi.unstubAllGlobals()
  })

  it('preserves the CSRF header on the pre-login response', async () => {
    send.mockResolvedValue(
      new Response(null, { status: 401, headers: { 'X-CSRF-Token': 'fictional-csrf' } }),
    )

    const response = await requestApi('/api/v1/auth/me')

    expect(response.status).toBe(401)
    expect(response.headers.get('X-CSRF-Token')).toBe('fictional-csrf')
    expect(send.mock.calls[0][1]).toMatchObject({ credentials: 'same-origin', cache: 'no-store' })
  })

  it('sets CSRF and keeps the refresh body separate from cookies', async () => {
    send.mockResolvedValue(new Response(null, { status: 200 }))

    await requestApi('/api/v1/auth/refresh', {
      method: 'POST',
      json: {},
      csrfToken: 'fictional-csrf',
    })

    const init = send.mock.calls[0][1]
    const headers = new Headers(init?.headers)
    expect(init).toMatchObject({
      method: 'POST',
      body: '{}',
      credentials: 'same-origin',
      redirect: 'error',
    })
    expect(headers.get('Content-Type')).toBe('application/json')
    expect(headers.get('X-CSRF-Token')).toBe('fictional-csrf')
    expect(headers.has('X-Identity-Client')).toBe(false)
  })

  it('sends bearer without cookies or CSRF to Patient', async () => {
    send.mockResolvedValue(new Response(null, { status: 200 }))
    const controller = new AbortController()

    await requestApi('/api/v1/patients', {
      accessToken: 'fictional-bearer',
      csrfToken: 'fictional-csrf',
      signal: controller.signal,
    })

    const init = send.mock.calls[0][1]
    const headers = new Headers(init?.headers)
    expect(init).toMatchObject({
      credentials: 'omit',
      cache: 'no-store',
      mode: 'same-origin',
      redirect: 'error',
    })
    expect(headers.get('Authorization')).toBe('Bearer fictional-bearer')
    expect(headers.has('X-CSRF-Token')).toBe(false)
    controller.abort()
    expect(init?.signal?.aborted).toBe(true)
  })

  it('does not send a request for an unknown route', async () => {
    await expect(requestApi('/actuator/health')).rejects.toThrow(TypeError)
    expect(send).not.toHaveBeenCalled()
  })
})
