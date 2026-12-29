import { invoke, isTauri } from '@tauri-apps/api/core'
import { NativeSession } from '../features/auth/application/native-session'
import { IdentityError } from '../features/auth/data-access/identity-api'
import { createNativeIdentityApi } from '../features/auth/data-access/native-identity-api'
import type { RefreshCredential } from '../features/auth/data-access/native-refresh-store'
import type { ApiTransport } from '../shared/api/client'
import { resolveApiRoute } from '../shared/api/routes'

const requestDesktopApi: ApiTransport = async (path, options = {}) => {
  const { method = 'GET', json, accessToken, idempotencyKey, signal, body: requestBody, headers } = options
  if (!resolveApiRoute(method, path)) throw new TypeError('Invalid API route')
  signal?.throwIfAborted()

  if (path.startsWith('/grpc/consultation/')) {
    if (!(requestBody instanceof Uint8Array)) throw new TypeError('Desktop gRPC-Web requests require a binary body')
    const result = await invoke<{
      status: number
      contentType: string | null
      headers: Record<string, string>
      body: number[]
    }>('request_grpc_web', {
      request: {
        method,
        path,
        body: Array.from(requestBody),
        accessToken,
        headers: Object.fromEntries(new Headers(headers).entries()),
      },
    })
    return new Response(new Uint8Array(result.body), {
      status: result.status,
      headers: result.contentType
        ? { ...result.headers, 'Content-Type': result.contentType }
        : result.headers,
    })
  }

  const { status, contentType, body } = await invoke<{
    status: number
    contentType: string | null
    body: string | null
  }>('request_api', {
    request: { method, path, json, accessToken, ...(idempotencyKey && { idempotencyKey }) },
  })

  signal?.throwIfAborted()
  return new Response(body, {
    status,
    headers: contentType ? { 'Content-Type': contentType } : undefined,
  })
}

async function storageOperation<T>(command: string, args?: Record<string, unknown>) {
  try {
    return await invoke<T>(command, args)
  } catch {
    throw new IdentityError('storage')
  }
}

const refreshStore = {
  read: () => storageOperation<RefreshCredential | null>('read_refresh'),
  write: (credential: RefreshCredential) => storageOperation<void>('write_refresh', { credential }),
  clear: () => storageOperation<void>('clear_refresh'),
}

export function createDesktopSession(clearQueries: () => void) {
  if (!isTauri()) throw new Error('AlergoAssist Desktop requires the Tauri application')
  return new NativeSession(
    clearQueries,
    createNativeIdentityApi(requestDesktopApi),
    refreshStore,
    requestDesktopApi,
  )
}
