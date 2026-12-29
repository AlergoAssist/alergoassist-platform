import { requestNativeApi } from '../../../shared/api/native-client'
import { IdentityError, type Access } from '../data-access/identity-api'
import { nativeIdentityApi } from '../data-access/native-identity-api'
import { nativeRefreshStore } from '../data-access/native-refresh-store'
import { SessionController } from './session-controller'

export class NativeSession extends SessionController {
  constructor(
    clearQueries: () => void,
    api = nativeIdentityApi,
    store = nativeRefreshStore,
    send = requestNativeApi,
  ) {
    const persist = async ({ access, refreshToken }: Awaited<ReturnType<typeof api.login>>) => {
      if (access.expiresAt <= Date.now()) throw new IdentityError('unauthorized')
      try {
        await store.write({ refreshToken, sessionExpiresAt: access.sessionExpiresAt })
      } catch (error) {
        await store.clear()
        throw error
      }
      return access
    }

    const rotate = async (
      credential: NonNullable<Awaited<ReturnType<typeof store.read>>>,
      prior?: Access,
    ) => {
      if (credential.sessionExpiresAt <= Date.now()) throw new IdentityError('unauthorized')
      const tokens = await api.refresh(credential.refreshToken)
      if (
        prior &&
        (tokens.access.claims.sid !== prior.claims.sid ||
          tokens.access.claims.sub !== prior.claims.sub)
      ) {
        throw new IdentityError('invalid')
      }
      return tokens
    }

    super(clearQueries, {
      send,
      login: async (credentials) => {
        await store.clear()
        return persist(await api.login(credentials))
      },
      refresh: async (prior) => {
        const credential = await store.read()
        return credential ? persist(await rotate(credential, prior)) : null
      },
      profile: api.profile,
      logout: async (access) => {
        // Keep a credential in memory only if a fresh bearer is needed for revocation.
        const now = Date.now()
        let credential
        try {
          if (access.expiresAt <= now && access.sessionExpiresAt > now)
            credential = await store.read()
        } finally {
          await store.clear()
        }
        if (access.sessionExpiresAt <= now) return
        if (access.expiresAt > now) return api.logout(access.token)
        if (!credential) throw new IdentityError('unauthorized')
        const tokens = await rotate(credential, access)
        await api.logout(tokens.access.token)
      },
      clear: store.clear,
    })
  }
}
