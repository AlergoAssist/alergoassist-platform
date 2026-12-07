import { registerPlugin } from '@capacitor/core'
import { IdentityError } from './identity-api'

export type RefreshCredential = { refreshToken: string; sessionExpiresAt: number }

interface RefreshTokenStorePlugin {
  read(): Promise<{ credential?: RefreshCredential }>
  write(credential: RefreshCredential): Promise<void>
  clear(): Promise<void>
}

const plugin = registerPlugin<RefreshTokenStorePlugin>('RefreshTokenStore')

async function storageOperation<T>(operation: () => Promise<T>) {
  try {
    return await operation()
  } catch {
    throw new IdentityError('storage')
  }
}

export const nativeRefreshStore = {
  read: () => storageOperation(async () => (await plugin.read()).credential ?? null),
  write: (credential: RefreshCredential) => storageOperation(() => plugin.write(credential)),
  clear: () => storageOperation(() => plugin.clear()),
}
