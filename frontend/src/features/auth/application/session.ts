import type { ApiRequest } from '../../../shared/api/client'
import type { Credentials, IdentityIssue, Profile } from '../data-access/identity-api'
import type { Capabilities } from './permissions'

export type SessionIssue = IdentityIssue | 'expired' | 'logout-unconfirmed' | 'account-changed'

export type AuthenticatedRequest = (
  path: string,
  options?: Omit<ApiRequest, 'accessToken' | 'csrfToken'>,
) => Promise<Response>

export type AuthenticatedGrpcRequest = (
  path: string,
  body: Uint8Array,
  options?: { signal?: AbortSignal },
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

export type OwnProfile = Pick<Profile, 'id' | 'firstName' | 'lastName' | 'username' | 'email'>

export interface Session {
  getSnapshot(): SessionSnapshot
  subscribe(listener: () => void): () => void
  connect(): () => void
  retry(): Promise<void> | undefined
  signIn(credentials: Credentials): Promise<void> | undefined
  signOut(): Promise<void>
  request: AuthenticatedRequest
  grpcRequest: AuthenticatedGrpcRequest
  endChangedSession(): void
  updateOwnProfile(profile: OwnProfile): void
}
