import { useEffect, type ReactNode } from 'react'
import { SessionContext } from './session-context'
import type { WebSession } from './web-session'

export function SessionProvider({
  session,
  children,
}: {
  session: WebSession
  children: ReactNode
}) {
  useEffect(() => session.connect(), [session])
  return <SessionContext.Provider value={session}>{children}</SessionContext.Provider>
}
