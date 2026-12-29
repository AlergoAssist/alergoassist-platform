import { createContext, useContext, useSyncExternalStore } from 'react'
import type { Session } from './session'

export const SessionContext = createContext<Session | null>(null)

export function useSession() {
  const session = useContext(SessionContext)
  if (!session) throw new Error('Session provider is missing')
  const state = useSyncExternalStore(session.subscribe, session.getSnapshot)
  return {
    state,
    signIn: session.signIn,
    signOut: session.signOut,
    retry: session.retry,
    request: session.request,
    grpcRequest: session.grpcRequest,
    endChangedSession: session.endChangedSession,
    updateOwnProfile: session.updateOwnProfile,
    getSnapshot: session.getSnapshot,
  }
}
