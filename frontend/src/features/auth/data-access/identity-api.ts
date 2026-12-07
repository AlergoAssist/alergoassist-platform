import { z } from 'zod'
import { requestApi } from '../../../shared/api/client'

export type IdentityIssue =
  'unauthorized' | 'forbidden' | 'unavailable' | 'rate-limited' | 'invalid'

export class IdentityError extends Error {
  constructor(readonly issue: IdentityIssue) {
    super(issue)
  }
}

const paths = {
  me: '/api/v1/auth/me',
  login: '/api/v1/auth/login',
  refresh: '/api/v1/auth/refresh',
  logout: '/api/v1/auth/logout',
}

const profileSchema = z.object({
  id: z.string().min(1),
  firstName: z.string(),
  lastName: z.string(),
  username: z.string(),
  email: z.string(),
  authProvider: z.enum(['LOCAL', 'ACTIVE_DIRECTORY']),
  status: z.literal('ACTIVE'),
  roles: z.array(z.string()),
})

const tokenSchema = z.object({
  accessToken: z.string().min(1),
  tokenType: z.literal('Bearer'),
  accessExpiresAt: z.string(),
  sessionExpiresAt: z.string(),
})

const claimsSchema = z.object({
  sub: z.string(),
  sid: z.string(),
  token_use: z.literal('access'),
  roles: z.array(z.string()),
  permissions: z.array(z.string()),
})

export type Profile = z.infer<typeof profileSchema>
export type Credentials = { username: string; password: string }
export type Access = {
  token: string
  expiresAt: number
  sessionExpiresAt: number
  claims: z.infer<typeof claimsSchema>
}

async function send(...args: Parameters<typeof requestApi>) {
  try {
    return await requestApi(...args)
  } catch {
    throw new IdentityError('unavailable')
  }
}

function requireStatus(response: Response, expected: number) {
  if (response.status === expected) return
  if (response.status === 401) throw new IdentityError('unauthorized')
  if (response.status === 403) throw new IdentityError('forbidden')
  if (response.status === 429) throw new IdentityError('rate-limited')
  throw new IdentityError(response.status >= 500 ? 'unavailable' : 'invalid')
}

async function readJson<T>(response: Response, schema: z.ZodType<T>) {
  try {
    const result = schema.safeParse(await response.json())
    if (result.success) return result.data
  } catch {
    // Keep server-controlled response bodies out of the UI and logs.
  }
  throw new IdentityError('invalid')
}

async function readAccess(response: Response): Promise<Access> {
  requireStatus(response, 200)
  const body = await readJson(response, tokenSchema)
  const expiresAt = Date.parse(body.accessExpiresAt)
  const sessionExpiresAt = Date.parse(body.sessionExpiresAt)
  if (
    !Number.isFinite(expiresAt) ||
    !Number.isFinite(sessionExpiresAt) ||
    expiresAt > sessionExpiresAt
  ) {
    throw new IdentityError('invalid')
  }

  try {
    const segments = body.accessToken.split('.')
    if (segments.length !== 3) throw new IdentityError('invalid')
    const payload = atob(segments[1].replaceAll('-', '+').replaceAll('_', '/'))
    // These claims guide the UI. Identity verifies the bearer on /me before publishing a session.
    const claims = claimsSchema.parse(JSON.parse(payload))
    return { token: body.accessToken, expiresAt, sessionExpiresAt, claims }
  } catch {
    throw new IdentityError('invalid')
  }
}

export const identityApi = {
  async csrf() {
    const response = await send(paths.me)
    requireStatus(response, 401)
    const token = response.headers.get('X-CSRF-Token')
    if (!token) throw new IdentityError('invalid')
    return token
  },

  async login(credentials: Credentials, csrfToken: string) {
    return readAccess(await send(paths.login, { method: 'POST', json: credentials, csrfToken }))
  },

  async refresh(csrfToken: string) {
    return readAccess(await send(paths.refresh, { method: 'POST', json: {}, csrfToken }))
  },

  async profile(accessToken: string) {
    const response = await send(paths.me, { accessToken })
    requireStatus(response, 200)
    return readJson(response, profileSchema)
  },

  async logout(accessToken: string, csrfToken: string) {
    requireStatus(await send(paths.logout, { method: 'POST', accessToken, csrfToken }), 204)
  },
}
