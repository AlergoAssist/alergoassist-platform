import { requestNativeApi } from '../../../shared/api/native-client'
import type { ApiTransport } from '../../../shared/api/client'
import {
  identityPaths as paths,
  identityTransport,
  readNativeTokens,
  readProfile,
  requireStatus,
  type Credentials,
} from './identity-api'

export function createNativeIdentityApi(request: ApiTransport) {
  const send = identityTransport(request)
  return {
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
}

export const nativeIdentityApi = createNativeIdentityApi(requestNativeApi)
