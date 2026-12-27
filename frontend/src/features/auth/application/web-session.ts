import { requestApi } from '../../../shared/api/client'
import { IdentityError, identityApi, webBearerIdentityApi } from '../data-access/identity-api'
import { SessionController } from './session-controller'

const sessionChannel = 'alergoassist-web-session'

export class WebSession extends SessionController {
  constructor(clearQueries: () => void, api = identityApi) {
    const directApi =
      Boolean(import.meta.env.VITE_WEB_API_ORIGIN) && import.meta.env.MODE !== 'qa-tunnel'
    let channel: BroadcastChannel | undefined

    super(
      clearQueries,
      {
        send: requestApi,
        login: async (credentials) => {
          if (directApi) {
            const tokens = await webBearerIdentityApi.login(credentials)
            return { ...tokens.access, refreshToken: tokens.refreshToken }
          }
          return api.login(credentials, await api.csrf())
        },
        refresh: async (prior) => {
          if (directApi) {
            if (!prior?.refreshToken) return null
            const tokens = await webBearerIdentityApi.refresh(prior.refreshToken)
            return { ...tokens.access, refreshToken: tokens.refreshToken }
          }
          return api.refresh(await api.csrf())
        },
        profile: directApi ? webBearerIdentityApi.profile : api.profile,
        logout: async (access) => {
          if (directApi) {
            await webBearerIdentityApi.logout(access.token)
            return
          }
          const csrf = await api.csrf()
          let bearer = access
          if (access.expiresAt <= Date.now()) {
            bearer = await api.refresh(csrf)
            if (bearer.claims.sid !== access.claims.sid) throw new IdentityError('unauthorized')
          }
          await api.logout(bearer.token, csrf)
        },
      },
      {
        connect(onChange) {
          if (typeof BroadcastChannel !== 'undefined') {
            channel = new BroadcastChannel(sessionChannel)
            channel.onmessage = ({ data }) => {
              if (data === 'session-changed') onChange()
            }
          }
          return () => {
            channel?.close()
            channel = undefined
          }
        },
        notify: () => channel?.postMessage('session-changed'),
        run(operation) {
          const locks = globalThis.navigator?.locks
          return locks
            ? locks.request(sessionChannel, operation)
            : Promise.resolve().then(operation)
        },
      },
    )
  }
}
