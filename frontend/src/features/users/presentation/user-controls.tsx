import { useId } from 'react'
import type { UseFormRegisterReturn } from 'react-hook-form'
import { FormField as UserField } from '@/shared/ui/form-controls'
import type { ProfileInput, Role, UserStatus } from '../data-access/users-api'
import { roleLabel, statusLabel } from './user-labels'

export {
  FormActions,
  OperationDialog as UserDialog,
  OperationFeedback as UserFeedback,
  FormField as UserField,
  type OperationControls,
} from '@/shared/ui/form-controls'

export function UserStatusBadge({ status }: { status: UserStatus }) {
  return (
    <span
      className={
        status === 'ACTIVE'
          ? 'inline-block rounded-full bg-clinical-tint px-2.5 py-1 text-xs font-semibold text-primary'
          : 'inline-block rounded-full bg-muted px-2.5 py-1 text-xs font-semibold text-muted-foreground'
      }
    >
      {statusLabel(status)}
    </span>
  )
}

export function ProfileFields({
  register,
  errors,
}: {
  register: (name: keyof ProfileInput) => UseFormRegisterReturn
  errors: Partial<Record<keyof ProfileInput, { message?: string }>>
}) {
  return (
    <div className="grid gap-4 sm:grid-cols-2">
      <UserField
        label="Nombre"
        registration={register('firstName')}
        error={errors.firstName?.message}
      />
      <UserField
        label="Apellido"
        registration={register('lastName')}
        error={errors.lastName?.message}
      />
      <UserField
        label="Nombre de usuario"
        registration={register('username')}
        error={errors.username?.message}
        autoComplete="off"
      />
      <UserField
        label="Correo electrónico"
        registration={register('email')}
        error={errors.email?.message}
        type="email"
        autoComplete="off"
      />
    </div>
  )
}

export function RoleFields({
  roles,
  registration,
  error,
}: {
  roles: Role[]
  registration: UseFormRegisterReturn
  error?: string
}) {
  const id = useId()
  return (
    <fieldset className="space-y-2" aria-describedby={error ? id : undefined}>
      <legend className="text-sm font-semibold">Roles</legend>
      <div className="grid gap-2 sm:grid-cols-2">
        {roles.map((role) => (
          <label
            key={role.id}
            className="flex min-h-10 items-center gap-2 rounded-lg border px-3 text-sm"
          >
            <input
              type="checkbox"
              className="size-4 shrink-0 accent-primary"
              value={role.name}
              {...registration}
            />
            <span>{roleLabel(role.name)}</span>
          </label>
        ))}
      </div>
      {error && (
        <p id={id} role="alert" className="text-sm text-destructive">
          {error}
        </p>
      )}
    </fieldset>
  )
}
