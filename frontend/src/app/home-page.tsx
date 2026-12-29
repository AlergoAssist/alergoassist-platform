import { ArrowRight, ClipboardPlus, Info, ShieldCheck, UsersRound } from 'lucide-react'
import { Link } from 'react-router'
import { useSession } from '@/features/auth/application/session-context'
import { paths } from '@/shared/navigation/paths'
import { Alert } from '@/shared/ui/alert'
import { Button } from '@/shared/ui/button'
import { Card } from '@/shared/ui/card'

const modules = [
  {
    capability: 'users',
    title: 'Usuarios',
    copy: 'Consulta y administra las cuentas, los roles y el acceso del personal del centro.',
    to: paths.users,
    icon: UsersRound,
    iconClass: 'bg-clinical-tint text-primary',
    action: 'Ver módulo de usuarios',
  },
  {
    capability: 'patients',
    title: 'Pacientes',
    copy: 'Consulta el directorio de pacientes y sus asignaciones a especialistas.',
    to: paths.patients,
    icon: ClipboardPlus,
    iconClass: 'bg-[#e7eff5] text-[#28576e]',
    action: 'Ver módulo de pacientes',
  },
] as const

export function HomePage() {
  const { state } = useSession()
  if (state.status !== 'authenticated') return null
  const available = modules.filter(({ capability }) => state.capabilities[capability])
  return (
    <div className="space-y-8 sm:space-y-9">
      <div>
        <h1 className="text-[1.875rem] leading-tight font-semibold tracking-tight text-primary sm:text-4xl">
          Administración clínica
        </h1>
        <p className="mt-2 text-sm leading-relaxed text-muted-foreground sm:text-base">
          Portal de usuarios y pacientes del centro de alergología.
        </p>
      </div>

      <section
        aria-labelledby="access-title"
        className="access-panel relative isolate overflow-hidden rounded-2xl border px-5 py-7 text-white shadow-sm sm:px-8 sm:py-8 lg:px-9"
      >
        <div className="relative z-10 max-w-[27rem] md:max-w-[62%]">
          <h2
            id="access-title"
            className="text-[1.5rem] leading-tight font-semibold tracking-tight sm:text-[1.75rem]"
          >
            Hola, {state.profile.firstName}
          </h2>
          <p className="mt-2.5 max-w-[25rem] text-sm leading-relaxed text-[#d5e9e5] sm:text-base">
            Consulta tu perfil y abre los módulos habilitados para tu cuenta.
          </p>
          <Button
            asChild
            className="mt-5 bg-[#c5eee1] text-petroleum hover:bg-white focus-visible:ring-white focus-visible:ring-offset-petroleum"
          >
            <Link to={paths.account}>
              Ver mi cuenta <ArrowRight aria-hidden="true" />
            </Link>
          </Button>
        </div>
        <div
          aria-hidden="true"
          className="access-illustration pointer-events-none absolute inset-y-0 right-[3%] hidden w-[36%] place-items-center md:grid"
        >
          <span className="absolute size-[17rem] rounded-full border border-[#9de0c8]/20" />
          <span className="absolute size-[13rem] rounded-full border border-[#9de0c8]/25" />
          <span className="absolute size-[9rem] rounded-full border border-[#9de0c8]/30" />
          <span className="relative grid size-[4.625rem] place-items-center rounded-2xl border border-[#b6e7d7]/50 bg-[#b0e6d7]/12 text-[#d1f5ea]">
            <ShieldCheck className="size-10" strokeWidth={1.5} />
          </span>
        </div>
      </section>

      <section aria-labelledby="module-title">
        <h2 id="module-title" className="mb-4 text-xl font-semibold tracking-tight">
          Módulos de trabajo
        </h2>
        <div className="grid gap-4 md:grid-cols-2 lg:gap-5">
          {available.map(({ title, copy, to, icon: Icon, iconClass, action }) => (
            <Card key={to} className="flex flex-col items-start p-5 sm:p-6">
              <span className={`grid size-11 place-items-center rounded-xl ${iconClass}`}>
                <Icon className="size-[1.35rem]" aria-hidden="true" />
              </span>
              <h3 className="mt-4 text-lg font-semibold tracking-tight">{title}</h3>
              <p className="mt-1.5 flex-1 text-sm leading-relaxed text-muted-foreground">{copy}</p>
              <Link
                to={to}
                className="mt-4 inline-flex min-h-9 items-center gap-2 rounded-sm text-sm font-semibold text-primary underline-offset-4 hover:underline"
              >
                {action}
                <ArrowRight className="size-4" aria-hidden="true" />
              </Link>
            </Card>
          ))}
        </div>
        {available.length === 0 && (
          <p className="text-sm text-muted-foreground">
            Tu cuenta todavía no tiene módulos habilitados.
          </p>
        )}
      </section>

      <Alert className="border-[#d3e5e0] bg-[#edf5f2]">
        <Info aria-hidden="true" />
        <div>
          <p className="font-semibold">Acceso según tu perfil</p>
          <p className="mt-1 leading-relaxed text-muted-foreground">
            Si necesitas acceso a otro módulo, consulta con la administración del centro.
          </p>
        </div>
      </Alert>
    </div>
  )
}
