import { CircleUserRound, ClipboardPlus, House, UsersRound } from 'lucide-react'
import { matchPath } from 'react-router'
import { paths } from '@/shared/navigation/paths'

export const workspaceLinks = [
  { to: paths.home, label: 'Inicio', icon: House },
  { to: paths.users, label: 'Usuarios', icon: UsersRound },
  { to: paths.patients, label: 'Pacientes', icon: ClipboardPlus },
]

export const accountLink = { to: paths.account, label: 'Mi cuenta', icon: CircleUserRound }

export function pageLabel(pathname: string) {
  if (matchPath(paths.userDetail, pathname)) return 'Detalle de usuario'
  if (matchPath(paths.patientDetail, pathname)) return 'Detalle de paciente'
  if (matchPath(paths.signIn, pathname)) return 'Iniciar sesión'

  return (
    [...workspaceLinks, accountLink].find(({ to }) => matchPath(to, pathname))?.label ??
    'Página no encontrada'
  )
}
