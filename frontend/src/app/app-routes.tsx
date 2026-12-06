import { LockKeyhole } from 'lucide-react'
import { Link, Navigate, Outlet, Route, Routes, useLocation } from 'react-router'
import type { Capabilities } from '@/features/auth/application/permissions'
import { useSession } from '@/features/auth/application/session-context'
import { AccountPage } from '@/features/auth/presentation/account-page'
import { SignInPage } from '@/features/auth/presentation/sign-in-page'
import { PatientDetailPage, PatientsPage } from '@/features/patients/presentation/patient-pages'
import { UserDetailPage, UsersPage } from '@/features/users/presentation/user-pages'
import { paths } from '@/shared/navigation/paths'
import { Button } from '@/shared/ui/button'
import { AppShell } from './app-shell'
import { HomePage } from './home-page'

export function AppRoutes() {
  return (
    <Routes>
      <Route path={paths.signIn} element={<SignInPage />} />
      <Route element={<RequireSession />}>
        <Route element={<AppShell />}>
          <Route index element={<HomePage />} />
          <Route path={paths.account} element={<AccountPage />} />
          <Route element={<RequireCapability capability="users" />}>
            <Route path={paths.users} element={<UsersPage />} />
            <Route path={paths.userDetail} element={<UserDetailPage />} />
          </Route>
          <Route element={<RequireCapability capability="patients" />}>
            <Route path={paths.patients} element={<PatientsPage />} />
            <Route path={paths.patientDetail} element={<PatientDetailPage />} />
          </Route>
          <Route path="*" element={<NotFoundPage />} />
        </Route>
      </Route>
    </Routes>
  )
}

function RequireSession() {
  const { state } = useSession()
  const { pathname, search, hash } = useLocation()
  if (state.status === 'checking') {
    return (
      <main className="grid min-h-dvh place-items-center px-4">
        <p role="status" className="text-sm text-muted-foreground">
          Verificando la sesión…
        </p>
      </main>
    )
  }
  if (state.status !== 'authenticated') {
    return <Navigate to={paths.signIn} replace state={{ from: pathname + search + hash }} />
  }
  return <Outlet />
}

function RequireCapability({ capability }: { capability: keyof Capabilities }) {
  const { state } = useSession()
  if (state.status === 'authenticated' && state.capabilities[capability]) return <Outlet />
  return (
    <div>
      <span className="mb-4 grid size-11 place-items-center rounded-xl bg-clinical-tint text-primary">
        <LockKeyhole className="size-5" aria-hidden="true" />
      </span>
      <h1 className="text-[1.875rem] font-semibold tracking-tight">Acceso denegado</h1>
      <p className="mt-2 text-muted-foreground">
        Tu cuenta no tiene permisos para abrir esta página.
      </p>
      <Button asChild className="mt-4">
        <Link to={paths.home}>Volver al inicio</Link>
      </Button>
    </div>
  )
}

function NotFoundPage() {
  return (
    <div>
      <h1 className="text-[1.875rem] font-semibold tracking-tight">Página no encontrada</h1>
      <Button asChild className="mt-4">
        <Link to={paths.home}>Volver al inicio</Link>
      </Button>
    </div>
  )
}
