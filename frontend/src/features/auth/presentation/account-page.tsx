import { useSession } from '../application/session-context'
import { Card } from '@/shared/ui/card'
import { OwnPasswordDialog } from '@/features/users/presentation/password-change'
import { roleLabel } from '@/features/users/presentation/user-labels'

export function AccountPage() {
  const { state } = useSession()
  if (state.status !== 'authenticated') return null
  const { profile } = state
  const details = [
    ['Nombre', `${profile.firstName} ${profile.lastName}`],
    ['Nombre de usuario', profile.username],
    ['Correo electrónico', profile.email],
    ['Roles', profile.roles.map(roleLabel).join(', ')],
    [
      'Proveedor de identidad',
      profile.authProvider === 'LOCAL' ? 'Cuenta local' : 'Directorio del centro',
    ],
  ]
  return (
    <div className="max-w-3xl space-y-6">
      <h1 className="text-[1.875rem] font-semibold tracking-tight sm:text-4xl">Mi cuenta</h1>
      <Card className="px-5 sm:px-6">
        <dl className="divide-y divide-border">
          {details.map(([label, value]) => (
            <div
              key={label}
              className="grid gap-1 py-4 sm:grid-cols-[12rem_minmax(0,1fr)] sm:gap-4"
            >
              <dt className="text-sm font-medium text-muted-foreground">{label}</dt>
              <dd className="text-sm break-words">{value}</dd>
            </div>
          ))}
        </dl>
      </Card>
      {profile.authProvider === 'LOCAL' && !state.ending && <OwnPasswordDialog />}
    </div>
  )
}
