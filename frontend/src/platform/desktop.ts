import { invoke, isTauri } from '@tauri-apps/api/core'
import { NativeSession } from '../features/auth/application/native-session'
import { IdentityError } from '../features/auth/data-access/identity-api'
import { createNativeIdentityApi } from '../features/auth/data-access/native-identity-api'
import type { RefreshCredential } from '../features/auth/data-access/native-refresh-store'
import type { ApiTransport } from '../shared/api/client'
import { resolveApiRoute } from '../shared/api/routes'

const requestDesktopApi: ApiTransport = async (path, options = {}) => {
  const { method = 'GET', json, accessToken, idempotencyKey, signal, body: requestBody, accept, contentType: requestContentType, headers } = options
  if (!resolveApiRoute(method, path)) throw new TypeError('Invalid API route')
  signal?.throwIfAborted()

  if (path.startsWith('/grpc/consultation/')) {
    const origin = import.meta.env.VITE_NATIVE_CONSULTATION_GRPC_WEB_URL
    if (!origin) throw new Error('Native consultation gRPC-Web endpoint is not configured')
    const requestHeaders = new Headers(headers)
    requestHeaders.set('Accept', accept ?? 'application/json, application/problem+json')
    if (accessToken) requestHeaders.set('Authorization', `Bearer ${accessToken}`)
    if (requestContentType) requestHeaders.set('Content-Type', requestContentType)
    return fetch(`${origin}${path}`, { method, headers: requestHeaders, body: requestBody as BodyInit | undefined, signal })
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
