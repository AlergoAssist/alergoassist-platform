import {
  IdentityError,
  type Access,
  type Credentials,
  type Profile,
} from '../data-access/identity-api'
import { ownPasswordPath } from '../data-access/routes'
import type { ApiTransport } from '../../../shared/api/client'
import { createUuid } from '../../../shared/ids/uuid'
import { workspaceAccess } from './permissions'
import type { AuthenticatedRequest, AuthenticatedGrpcRequest, OwnProfile, Session, SessionSnapshot } from './session'

type SessionTransport = {
  send: ApiTransport
  login(credentials: Credentials): Promise<Access>
  refresh(prior?: Access): Promise<Access | null>
  profile(accessToken: string): Promise<Profile>
  logout(access: Access): Promise<void>
  clear?(): Promise<void>
}

type SessionCoordination = {
  connect(onChange: () => void): () => void
  notify(): void
  run(operation: () => Promise<void>): Promise<void>
}

function requireCurrent(access: Access) {
  if (access.expiresAt <= Date.now()) throw new IdentityError('unauthorized')
}

function issueOf(error: unknown) {
  return error instanceof IdentityError ? error.issue : 'unavailable'
}

function sameScope(previous: readonly string[], next: readonly string[]) {
  return previous.length === next.length && previous.every((value) => next.includes(value))
}

export class SessionController implements Session {
  private snapshot: SessionSnapshot = { status: 'checking' }
  private active?: Access
  private pending?: Promise<void>
  private cleaning?: Promise<void>
  private timer?: ReturnType<typeof setTimeout>
  private checkAt = Infinity
  private generation = 0
  private readonly listeners = new Set<() => void>()

  constructor(
    private readonly clearQueries: () => void,
    private readonly transport: SessionTransport,
    private readonly coordination?: SessionCoordination,
  ) {}

  getSnapshot = () => this.snapshot

  subscribe = (listener: () => void) => {
    this.listeners.add(listener)
    return () => {
      this.listeners.delete(listener)
    }
  }

  connect = () => {
    const disconnect = this.coordination?.connect(() => {
      this.generation++
      this.reset({ status: 'signed-out' })
    })
    const check = () => {
      if (document.visibilityState === 'visible' && Date.now() >= this.checkAt) void this.renew()
    }
    document.addEventListener('visibilitychange', check)
    window.addEventListener('focus', check)
    if (this.snapshot.status === 'checking') void this.retry()
    return () => {
      document.removeEventListener('visibilitychange', check)
      window.removeEventListener('focus', check)
      disconnect?.()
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
        const access = await this.transport.login(credentials)
        if (current()) this.coordination?.notify()
        await this.adopt(access, current)
      } catch (error) {
        await this.discard({ status: 'signed-out', issue: issueOf(error) }, current)
      }
    })
  }

  signOut = async () => {
    const original = this.active
    if (this.snapshot.status !== 'authenticated' || this.snapshot.ending || !original) return
    const generation = this.generation
    this.publish({ ...this.snapshot, ending: true })
    await this.pending
    if (generation !== this.generation) return

    return this.run(async (current) => {
      try {
        await this.transport.logout(this.active ?? original)
        if (current()) {
          this.coordination?.notify()
          this.reset({ status: 'signed-out' })
        }
      } catch (error) {
        if (current()) {
          const issue = issueOf(error) === 'storage' ? 'storage' : 'logout-unconfirmed'
          this.reset({ status: 'signed-out', issue })
        }
      }
    })
  }

  endChangedSession = () => {
    this.generation++
    this.coordination?.notify()
    this.reset({ status: 'signed-out', issue: 'account-changed' })
    if (!this.transport.clear) return

    // A rotation already in flight may finish writing before the credential is erased.
    const generation = this.generation
    const before = this.cleaning ?? this.pending ?? Promise.resolve()
    const cleaning = before
      .then(() => this.clearStored(() => generation === this.generation))
      .finally(() => {
        if (this.cleaning === cleaning) this.cleaning = undefined
      })
    this.cleaning = cleaning
  }

  updateOwnProfile = ({ id, firstName, lastName, username, email }: OwnProfile) => {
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
    const response = await this.transport.send(path, { ...options, accessToken: active.token })
    this.activeForRequest(original.claims.sid)

    // Password change also returns 401 for an incorrect current password.
    if (response.status !== 401 || path === ownPasswordPath) return response
    if (this.active === active) await this.renew()

    // A rejected write needs an explicit resubmission after renewal.
    if (options?.method && options.method !== 'GET') return response
    const renewed = this.activeForRequest(original.claims.sid)
    requireCurrent(renewed)
    options?.signal?.throwIfAborted()
    const retried = await this.transport.send(path, { ...options, accessToken: renewed.token })
    this.activeForRequest(original.claims.sid)
    if (retried.status === 401 && this.active === renewed) {
      await this.run((current) => this.discard({ status: 'signed-out', issue: 'expired' }, current))
    }
    return retried
  }

  grpcRequest: AuthenticatedGrpcRequest = (path, body, options) =>
    this.request(path, {
      method: 'POST',
      body: body as unknown as BodyInit,
      accept: 'application/grpc-web+proto',
      contentType: 'application/grpc-web+proto',
      headers: { 'x-grpc-web': '1', 'grpc-timeout': '10S', 'x-correlation-id': createUuid() },
      signal: options?.signal,
    })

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
        const access = await this.transport.refresh(prior)
        if (access) await this.adopt(access, current)
        else if (current()) {
          this.reset({ status: 'signed-out', issue: prior ? 'expired' : undefined })
        }
      } catch (error) {
        if (!current()) return
        const issue = issueOf(error)
        if (issue === 'unauthorized') {
          await this.discard(
            { status: 'signed-out', issue: prior || this.transport.clear ? 'expired' : undefined },
            current,
          )
        } else if (issue === 'invalid' && this.transport.clear) {
          await this.discard({ status: 'signed-out', issue }, current)
        } else if (this.snapshot.status === 'authenticated' && this.snapshot.ending) {
          // The queued logout owns the final state.
          return
        } else {
          this.reset({ status: 'blocked', issue })
        }
      }
    })
  }

  private run(operation: (current: () => boolean) => Promise<void>): Promise<void> {
    if (this.cleaning) return this.cleaning.then(() => this.run(operation))
    if (this.pending) return this.pending
    const generation = this.generation
    const current = () => generation === this.generation
    const execute = async () => {
      if (current()) await operation(current)
    }
    const pending = this.coordination?.run(execute) ?? Promise.resolve().then(execute)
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
    if (!current()) return
    requireCurrent(access)
    const profile = await this.transport.profile(access.token)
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

  private async discard(snapshot: SessionSnapshot, current: () => boolean) {
    if (!current()) return
    this.reset(snapshot)
    await this.clearStored(current)
  }

  private async clearStored(current: () => boolean) {
    try {
      await this.transport.clear?.()
    } catch {
      if (current()) this.reset({ status: 'signed-out', issue: 'storage' })
    }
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
