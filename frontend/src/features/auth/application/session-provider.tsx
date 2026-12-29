import { useEffect, type ReactNode } from 'react'
import { SessionContext } from './session-context'
import type { Session } from './session'

export function SessionProvider({ session, children }: { session: Session; children: ReactNode }) {
  useEffect(() => session.connect(), [session])
  return <SessionContext.Provider value={session}>{children}</SessionContext.Provider>
}
