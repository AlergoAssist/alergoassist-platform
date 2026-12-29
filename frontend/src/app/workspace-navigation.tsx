import { CircleHelp, HeartPulse } from 'lucide-react'
import { Link, NavLink } from 'react-router'
import { paths } from '@/shared/navigation/paths'
import {
  Dialog,
  DialogContent,
  DialogDescription,
  DialogTitle,
  DialogTrigger,
} from '@/shared/ui/dialog'
import { useSession } from '@/features/auth/application/session-context'
import { accountLink, permittedLinks } from './application/navigation'

export function WorkspaceBrand({ onNavigate }: { onNavigate?: () => void }) {
  return (
    <Link
      to={paths.home}
      className="workspace-brand flex w-fit items-center gap-3 rounded-lg"
      onClick={onNavigate}
    >
      <span className="grid size-10 shrink-0 place-items-center rounded-xl bg-[#80d7be] text-petroleum">
        <HeartPulse className="size-6" strokeWidth={2} aria-hidden="true" />
      </span>
      <span className="leading-tight">
        <span className="block text-[1.125rem] font-semibold tracking-tight">AlergoAssist</span>
        <span className="mt-1 block text-xs text-sidebar-muted">Administración clínica</span>
      </span>
    </Link>
  )
}

export function WorkspaceNavigation({ onNavigate }: { onNavigate?: () => void }) {
  const { state } = useSession()
  const AccountIcon = accountLink.icon
  const links = state.status === 'authenticated' ? permittedLinks(state.capabilities) : []

  return (
    <nav
      aria-label="Navegación principal"
      className="flex min-h-0 flex-1 flex-col justify-between gap-8"
    >
      <div>
        <p className="mb-3 px-3 text-[0.6875rem] font-semibold tracking-[0.13em] text-sidebar-muted uppercase">
          Espacio de trabajo
        </p>
        <ul className="grid gap-1.5">
          {links.map(({ to, label, icon: Icon }) => (
            <li key={to}>
              <NavLink
                to={to}
                end={to === paths.home}
                className="sidebar-link"
                onClick={onNavigate}
              >
                <Icon className="size-[1.125rem] shrink-0" aria-hidden="true" />
                {label}
              </NavLink>
            </li>
          ))}
        </ul>
      </div>
      <ul className="grid gap-1.5 border-t border-white/15 pt-4">
        <li>
          <NavLink to={accountLink.to} className="sidebar-link" onClick={onNavigate}>
            <AccountIcon className="size-[1.125rem] shrink-0" aria-hidden="true" />
            {accountLink.label}
          </NavLink>
        </li>
        <li>
          <Dialog>
            <DialogTrigger className="sidebar-link w-full">
              <CircleHelp className="size-[1.125rem] shrink-0" aria-hidden="true" />
              Ayuda de acceso
            </DialogTrigger>
            <DialogContent>
              <DialogTitle>Ayuda de acceso</DialogTitle>
              <DialogDescription>
                Si necesitas acceso a un módulo, consulta con la administración del centro.
              </DialogDescription>
            </DialogContent>
          </Dialog>
        </li>
      </ul>
    </nav>
  )
}
