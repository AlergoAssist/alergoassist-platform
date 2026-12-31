import { Bell, CalendarDays, CircleUserRound, ClipboardPlus, House, UsersRound } from 'lucide-react'
import { matchPath } from 'react-router'
import type { Capabilities } from '@/features/auth/application/permissions'
import { paths } from '@/shared/navigation/paths'

export const workspaceLinks = [
  { to: paths.home, label: 'Inicio', icon: House },
  { to: paths.notifications, label: 'Notificaciones', icon: Bell },
  { to: paths.users, label: 'Usuarios', icon: UsersRound, capability: 'users' as const },
  { to: paths.patients, label: 'Pacientes', icon: ClipboardPlus, capability: 'patients' as const },
  {
    to: paths.appointments,
    label: 'Citas',
    icon: CalendarDays,
    capability: 'appointments' as const,
  },
]

export function permittedLinks(capabilities: Capabilities) {
  return workspaceLinks.filter(({ capability }) => !capability || capabilities[capability])
}

export const accountLink = { to: paths.account, label: 'Mi cuenta', icon: CircleUserRound }

export function pageLabel(pathname: string) {
  if (matchPath(paths.appointmentBooking, pathname)) return 'Registrar cita'
  if (matchPath(paths.appointmentSchedules, pathname)) return 'Agendas médicas'
  if (matchPath(paths.appointmentDetail, pathname)) return 'Detalle de cita'
  if (matchPath(paths.consultation, pathname)) return 'Atención médica'
  if (matchPath(paths.userDetail, pathname)) return 'Detalle de usuario'
  if (matchPath(paths.patientDetail, pathname)) return 'Detalle de paciente'
  if (matchPath(paths.signIn, pathname)) return 'Iniciar sesión'

  return (
    [...workspaceLinks, accountLink].find(({ to }) => matchPath(to, pathname))?.label ??
    'Página no encontrada'
  )
}
