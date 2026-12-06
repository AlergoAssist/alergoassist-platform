import { ChevronRight, House, LogOut, Menu } from 'lucide-react'
import { useEffect, useRef, useState } from 'react'
import { Link, Outlet, useLocation } from 'react-router'
import { useSession } from '@/features/auth/application/session-context'
import { paths } from '@/shared/navigation/paths'
import { Button } from '@/shared/ui/button'
import {
  Dialog,
  DialogContent,
  DialogDescription,
  DialogTitle,
  DialogTrigger,
} from '@/shared/ui/dialog'
import { pageLabel } from './application/navigation'
import { DeferredRoute } from './deferred-route'
import { WorkspaceBrand, WorkspaceNavigation } from './workspace-navigation'

export { HomePage } from './home-page'

export function AppShell() {
  const { state, signOut } = useSession()
  const { pathname } = useLocation()
  const title = pageLabel(pathname)
  const [menuOpen, setMenuOpen] = useState(false)
  const mainRef = useRef<HTMLElement>(null)
  const previousPath = useRef(pathname)

  useEffect(() => {
    document.title = `${title} | AlergoAssist`
    if (previousPath.current !== pathname) {
      mainRef.current?.focus()
      previousPath.current = pathname
    }
  }, [pathname, title])

  return (
    <div className="min-h-dvh lg:grid lg:grid-cols-[15.5rem_minmax(0,1fr)]">
      <a
        href="#contenido"
        className="sr-only z-[60] rounded-md bg-card px-4 py-3 focus:not-sr-only focus:fixed focus:top-2 focus:left-2"
      >
        Saltar al contenido
      </a>
      <aside
        className="sticky top-0 hidden h-dvh flex-col gap-12 overflow-y-auto bg-petroleum px-4 py-7 text-sidebar-foreground lg:flex"
        aria-label="Panel lateral"
      >
        <div className="px-2">
          <WorkspaceBrand />
        </div>
        <WorkspaceNavigation />
      </aside>
      <div className="min-w-0">
        <header className="border-b bg-card">
          <div className="mx-auto flex min-h-16 max-w-[83rem] items-center justify-between gap-3 px-4 sm:px-8 xl:px-12">
            <div className="flex min-w-0 items-center gap-3">
              <div className="lg:hidden">
                <Dialog open={menuOpen} onOpenChange={setMenuOpen}>
                  <DialogTrigger asChild>
                    <Button variant="outline" size="icon" aria-label="Abrir menú">
                      <Menu aria-hidden="true" />
                    </Button>
                  </DialogTrigger>
                  <DialogContent className="workspace-drawer top-0 left-0 flex h-dvh max-h-none w-[min(19rem,calc(100%-2rem))] translate-x-0 translate-y-0 flex-col gap-10 rounded-none border-none bg-petroleum p-5 pt-14 text-sidebar-foreground">
                    <DialogTitle className="sr-only">Menú principal</DialogTitle>
                    <DialogDescription className="sr-only">
                      Navegación de AlergoAssist.
                    </DialogDescription>
                    <WorkspaceBrand onNavigate={() => setMenuOpen(false)} />
                    <WorkspaceNavigation onNavigate={() => setMenuOpen(false)} />
                  </DialogContent>
                </Dialog>
              </div>
              <Link
                to={paths.home}
                className="truncate rounded-sm font-semibold tracking-tight lg:hidden"
              >
                AlergoAssist
              </Link>
              <nav
                aria-label="Ruta de navegación"
                className="hidden items-center gap-2.5 text-sm lg:flex"
              >
                <House className="size-4 text-muted-foreground" aria-hidden="true" />
                {pathname !== paths.home && (
                  <>
                    <Link
                      to={paths.home}
                      className="rounded-sm text-muted-foreground hover:underline"
                    >
                      Inicio
                    </Link>
                    <ChevronRight className="size-3.5 text-muted-foreground" aria-hidden="true" />
                  </>
                )}
                <span aria-current="page" className="font-semibold">
                  {title}
                </span>
              </nav>
            </div>
            {state.status === 'authenticated' && (
              <Button
                variant="outline"
                className="min-h-10 border-border px-3 sm:px-4"
                onClick={() => {
                  void signOut()
                }}
                disabled={state.ending}
              >
                <LogOut aria-hidden="true" /> {state.ending ? 'Cerrando sesión…' : 'Cerrar sesión'}
              </Button>
            )}
          </div>
        </header>
        <main
          id="contenido"
          ref={mainRef}
          tabIndex={-1}
          className="mx-auto max-w-[83rem] px-4 py-8 outline-none sm:px-8 sm:py-10 xl:px-12"
        >
          <DeferredRoute key={pathname}>
            <Outlet />
          </DeferredRoute>
        </main>
      </div>
    </div>
  )
}
