import { Link, Route, Routes } from 'react-router'
import { AccountPage, SignInPage } from '@/features/auth/presentation/access-pages'
import { PatientDetailPage, PatientsPage } from '@/features/patients/presentation/patient-pages'
import { UserDetailPage, UsersPage } from '@/features/users/presentation/user-pages'
import { paths } from '@/shared/navigation/paths'
import { Button } from '@/shared/ui/button'
import { AppShell } from './app-shell'
import { HomePage } from './home-page'

export function AppRoutes() {
  return (
    <Routes>
      <Route element={<AppShell />}>
        <Route index element={<HomePage />} />
        <Route path={paths.signIn} element={<SignInPage />} />
        <Route path={paths.account} element={<AccountPage />} />
        <Route path={paths.users} element={<UsersPage />} />
        <Route path={paths.userDetail} element={<UserDetailPage />} />
        <Route path={paths.patients} element={<PatientsPage />} />
        <Route path={paths.patientDetail} element={<PatientDetailPage />} />
        <Route path="*" element={<NotFoundPage />} />
      </Route>
    </Routes>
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
