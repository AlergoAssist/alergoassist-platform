import { Component, Suspense, type ReactNode } from 'react'
import { Button } from '@/shared/ui/button'

class RouteErrorBoundary extends Component<{ children: ReactNode }, { failed: boolean }> {
  state = { failed: false }

  static getDerivedStateFromError() {
    return { failed: true }
  }

  render() {
    if (!this.state.failed) return this.props.children

    return (
      <div className="space-y-3 px-4 py-6">
        <div role="alert">
          <h1 className="text-2xl font-semibold">No se pudo cargar la página</h1>
          <p className="mt-1 text-sm text-muted-foreground">
            Vuelve a cargar la página para recuperar el acceso.
          </p>
        </div>
        <Button variant="outline" onClick={() => window.location.reload()}>
          Recargar página
        </Button>
      </div>
    )
  }
}

export function DeferredRoute({ children }: { children: ReactNode }) {
  return (
    <RouteErrorBoundary>
      <Suspense
        fallback={
          <p role="status" className="px-4 py-6 text-sm text-muted-foreground">
            Cargando página…
          </p>
        }
      >
        {children}
      </Suspense>
    </RouteErrorBoundary>
  )
}
