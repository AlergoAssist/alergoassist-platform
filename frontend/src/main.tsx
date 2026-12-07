import { QueryClient, QueryClientProvider } from '@tanstack/react-query'
import { Capacitor } from '@capacitor/core'
import { StrictMode } from 'react'
import { createRoot } from 'react-dom/client'
import { BrowserRouter } from 'react-router'
import { SessionProvider } from './features/auth/application/session-provider'
import { NativeSession } from './features/auth/application/native-session'
import { WebSession } from './features/auth/application/web-session'
import { AppRoutes } from './app/app-routes'
import './app/styles.css'

const queryClient = new QueryClient({
  defaultOptions: { queries: { retry: false }, mutations: { retry: false } },
})
const clearQueries = () => queryClient.clear()
const session =
  Capacitor.getPlatform() === 'android'
    ? new NativeSession(clearQueries)
    : new WebSession(clearQueries)

const root = document.getElementById('root')
if (!root) throw new Error('Application root is missing')

createRoot(root).render(
  <StrictMode>
    <QueryClientProvider client={queryClient}>
      <SessionProvider session={session}>
        <BrowserRouter>
          <AppRoutes />
        </BrowserRouter>
      </SessionProvider>
    </QueryClientProvider>
  </StrictMode>,
)
