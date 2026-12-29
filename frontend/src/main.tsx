import { QueryClient, QueryClientProvider } from '@tanstack/react-query'
import { Capacitor } from '@capacitor/core'
import { StrictMode } from 'react'
import { createRoot } from 'react-dom/client'
import { BrowserRouter, HashRouter } from 'react-router'
import { SessionProvider } from './features/auth/application/session-provider'
import { NativeSession } from './features/auth/application/native-session'
import { WebSession } from './features/auth/application/web-session'
import { AppRoutes } from './app/app-routes'
import './app/styles.css'

const queryClient = new QueryClient({
  defaultOptions: { queries: { retry: false }, mutations: { retry: false } },
})
const clearQueries = () => queryClient.clear()

async function start() {
  const root = document.getElementById('root')
  if (!root) throw new Error('Application root is missing')

  const desktop = import.meta.env.MODE === 'desktop'
  const Router = desktop ? HashRouter : BrowserRouter
  const session = desktop
    ? (await import('./platform/desktop')).createDesktopSession(clearQueries)
    : Capacitor.getPlatform() === 'android'
      ? new NativeSession(clearQueries)
      : new WebSession(clearQueries)

  createRoot(root).render(
    <StrictMode>
      <QueryClientProvider client={queryClient}>
        <SessionProvider session={session}>
          <Router>
            <AppRoutes />
          </Router>
        </SessionProvider>
      </QueryClientProvider>
    </StrictMode>,
  )
}

void start()
