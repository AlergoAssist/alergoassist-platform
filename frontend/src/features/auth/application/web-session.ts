import {
  IdentityError,
  identityApi,
  type Access,
  type Credentials,
  type IdentityIssue,
  type Profile,
} from '../data-access/identity-api'
import { ownPasswordPath } from '../data-access/routes'
import { requestApi, type ApiRequest } from '../../../shared/api/client'
import { workspaceAccess, type Capabilities } from './permissions'

type SessionIssue = IdentityIssue | 'expired' | 'logout-unconfirmed' | 'account-changed'

export type AuthenticatedRequest = (
  path: string,
  options?: Omit<ApiRequest, 'accessToken' | 'csrfToken'>,
) => Promise<Response>

export type SessionSnapshot =
  | { status: 'checking' }
  | { status: 'signed-out'; issue?: SessionIssue }
  | { status: 'blocked'; issue: IdentityIssue }
  | {
      status: 'authenticated'
      profile: Profile
      capabilities: Capabilities
      roles: readonly string[]
      permissions: readonly string[]
      ending: boolean
    }

const sessionChannel = 'alergoassist-web-session'

function requireCurrent(access: Access) {
  if (access.expiresAt <= Date.now()) throw new IdentityError('unauthorized')
}

function issueOf(error: unknown) {
  return error instanceof IdentityError ? error.issue : 'unavailable'
}

function sameScope(previous: readonly string[], next: readonly string[]) {
  return previous.length === next.length && previous.every((value) => next.includes(value))
}

export class WebSession {
  private snapshot: SessionSnapshot = { status: 'checking' }
  private active?: Access
  private pending?: Promise<void>
  private timer?: ReturnType<typeof setTimeout>
  private checkAt = Infinity
  private generation = 0
  private channel?: BroadcastChannel
  private readonly listeners = new Set<() => void>()

  constructor(
    private readonly clearQueries: () => void,
    private readonly api = identityApi,
  ) {}

  getSnapshot = () => this.snapshot

  subscribe = (listener: () => void) => {
    this.listeners.add(listener)
    return () => {
      this.listeners.delete(listener)
    }
  }

  connect = () => {
    if (typeof BroadcastChannel !== 'undefined') {
      this.channel = new BroadcastChannel(sessionChannel)
      this.channel.onmessage = ({ data }) => {
        if (data === 'session-changed') {
          this.generation++
          this.reset({ status: 'signed-out' })
        }
      }
    }
    const check = () => {
      if (document.visibilityState === 'visible' && Date.now() >= this.checkAt) void this.renew()
    }
    document.addEventListener('visibilitychange', check)
    window.addEventListener('focus', check)
    if (this.snapshot.status === 'checking') void this.retry()
    return () => {
      document.removeEventListener('visibilitychange', check)
      window.removeEventListener('focus', check)
      this.channel?.close()
      this.channel = undefined
    }
  }

  retry = () => {
    if (this.snapshot.status === 'checking' || this.snapshot.status === 'blocked')
      return this.renew()
  }

  signIn = (credentials: Credentials) => {
    if (this.snapshot.status !== 'signed-out' && this.snapshot.status !== 'blocked') return
    return this.run(async (current) => {
      try {
        const csrf = await this.api.csrf()
        const access = await this.api.login(credentials, csrf)
        if (current()) this.channel?.postMessage('session-changed')
        await this.adopt(access, current)
      } catch (error) {
        if (current()) this.reset({ status: 'signed-out', issue: issueOf(error) })
      }
    })
  }

  signOut = async () => {
    if (this.snapshot.status !== 'authenticated' || this.snapshot.ending) return
    const generation = this.generation
    this.publish({ ...this.snapshot, ending: true })
    await this.pending
    if (generation !== this.generation || !this.active) return

    return this.run(async (current) => {
      try {
        const csrf = await this.api.csrf()
        let access = this.active!
        if (access.expiresAt <= Date.now()) {
          const refreshed = await this.api.refresh(csrf)
          if (refreshed.claims.sid !== access.claims.sid) throw new IdentityError('unauthorized')
          access = refreshed
        }
        await this.api.logout(access.token, csrf)
        if (current()) {
          this.channel?.postMessage('session-changed')
          this.reset({ status: 'signed-out' })
        }
      } catch {
        if (current()) this.reset({ status: 'signed-out', issue: 'logout-unconfirmed' })
      }
    })
  }

  endChangedSession = () => {
    this.generation++
    this.channel?.postMessage('session-changed')
    this.reset({ status: 'signed-out', issue: 'account-changed' })
  }

  updateOwnProfile = ({
    id,
    firstName,
    lastName,
    username,
    email,
  }: Pick<Profile, 'id' | 'firstName' | 'lastName' | 'username' | 'email'>) => {
    const state = this.snapshot
    if (state.status === 'authenticated' && !state.ending && state.profile.id === id) {
      this.publish({
        ...state,
        profile: { ...state.profile, firstName, lastName, username, email },
      })
    }
  }

  request: AuthenticatedRequest = async (path, options) => {
    const original = this.activeForRequest()
    if (this.pending) await this.pending
    let active = this.activeForRequest(original.claims.sid)
    if (active.expiresAt <= Date.now()) {
      await this.renew()
      active = this.activeForRequest(original.claims.sid)
    }
    requireCurrent(active)
    options?.signal?.throwIfAborted()
    const response = await requestApi(path, { ...options, accessToken: active.token })
    this.activeForRequest(original.claims.sid)

    // Password change also returns 401 for an incorrect current password.
    if (response.status !== 401 || path === ownPasswordPath) return response
    if (this.active?.token === active.token) await this.renew()

    // A rejected write needs an explicit resubmission after renewal.
    if (options?.method && options.method !== 'GET') return response
    const renewed = this.activeForRequest(original.claims.sid)
    requireCurrent(renewed)
    options?.signal?.throwIfAborted()
    const retried = await requestApi(path, { ...options, accessToken: renewed.token })
    this.activeForRequest(original.claims.sid)
    if (retried.status === 401 && this.active?.token === renewed.token) {
      this.generation++
      this.reset({ status: 'signed-out', issue: 'expired' })
    }
    return retried
  }

  private activeForRequest(sessionId?: string) {
    const active = this.active
    if (
      this.snapshot.status !== 'authenticated' ||
      this.snapshot.ending ||
      !active ||
      (sessionId !== undefined && active.claims.sid !== sessionId)
    ) {
      throw new IdentityError('unauthorized')
    }
    return active
  }

  private renew() {
    if (this.snapshot.status === 'authenticated' && this.snapshot.ending) return
    const prior = this.active
    this.stopTimer()
    return this.run(async (current) => {
      try {
        if (prior && prior.sessionExpiresAt <= Date.now()) throw new IdentityError('unauthorized')
        const csrf = await this.api.csrf()
        const access = await this.api.refresh(csrf)
        await this.adopt(access, current)
      } catch (error) {
        if (!current()) return
        const issue = issueOf(error)
        this.reset(
          issue === 'unauthorized'
            ? { status: 'signed-out', issue: prior ? 'expired' : undefined }
            : { status: 'blocked', issue },
        )
      }
    })
  }

  private run(operation: (current: () => boolean) => Promise<void>) {
    if (this.pending) return this.pending
    const generation = this.generation
    const current = () => generation === this.generation
    const execute = async () => {
      if (current()) await operation(current)
    }
    const lock = globalThis.navigator?.locks
    const pending = lock ? lock.request(sessionChannel, execute) : Promise.resolve().then(execute)
    this.pending = pending
      .catch(() => {
        if (current()) this.reset({ status: 'blocked', issue: 'unavailable' })
      })
      .finally(() => {
        this.pending = undefined
      })
    return this.pending
  }

  private async adopt(access: Access, current: () => boolean) {
    requireCurrent(access)
    const profile = await this.api.profile(access.token)
    if (!current()) return
    requireCurrent(access)
    if (profile.id !== access.claims.sub) throw new IdentityError('invalid')
    const roles = profile.roles.filter((role) => access.claims.roles.includes(role))
    const permissions = access.claims.permissions
    const previous = this.snapshot
    if (
      previous.status !== 'authenticated' ||
      previous.profile.id !== profile.id ||
      this.active?.claims.sid !== access.claims.sid ||
      !sameScope(previous.roles, roles) ||
      !sameScope(previous.permissions, permissions)
    ) {
      this.clearQueries()
    }
    const ending = previous.status === 'authenticated' && previous.ending
    this.active = access
    this.publish({
      status: 'authenticated',
      profile,
      ending,
      roles,
      permissions,
      capabilities: workspaceAccess(roles, permissions),
    })
    this.stopTimer()
    if (ending) return
    const duration = access.expiresAt - Date.now()
    const lead =
      access.expiresAt === access.sessionExpiresAt ? 0 : Math.min(30_000, Math.floor(duration / 10))
    this.checkAt = access.expiresAt - lead
    this.timer = setTimeout(
      () => {
        void this.renew()
      },
      Math.max(1, this.checkAt - Date.now()),
    )
  }

  private stopTimer() {
    clearTimeout(this.timer)
    this.checkAt = Infinity
  }

  private reset(snapshot: SessionSnapshot) {
    this.stopTimer()
    this.active = undefined
    this.clearQueries()
    this.publish(snapshot)
  }

  private publish(snapshot: SessionSnapshot) {
    this.snapshot = snapshot
    for (const listener of this.listeners) listener()
  }
}
