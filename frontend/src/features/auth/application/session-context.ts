import { createContext, useContext, useSyncExternalStore } from 'react'
import type { WebSession } from './web-session'

export const SessionContext = createContext<WebSession | null>(null)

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
    endChangedSession: session.endChangedSession,
    updateOwnProfile: session.updateOwnProfile,
    getSnapshot: session.getSnapshot,
  }
}
