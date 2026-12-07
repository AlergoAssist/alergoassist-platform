import { requestNativeApi } from '../../../shared/api/native-client'
import {
  identityPaths as paths,
  identityTransport,
  readNativeTokens,
  readProfile,
  requireStatus,
  type Credentials,
} from './identity-api'

const send = identityTransport(requestNativeApi)

export const nativeIdentityApi = {
  async login(credentials: Credentials) {
    return readNativeTokens(await send(paths.login, { method: 'POST', json: credentials }))
  },

  async refresh(refreshToken: string) {
    return readNativeTokens(await send(paths.refresh, { method: 'POST', json: { refreshToken } }))
  },

  async profile(accessToken: string) {
    return readProfile(await send(paths.me, { accessToken }))
  },

  async logout(accessToken: string) {
    requireStatus(await send(paths.logout, { method: 'POST', accessToken }), 204)
  },
}
