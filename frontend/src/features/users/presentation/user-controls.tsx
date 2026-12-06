import { CircleAlert, CircleCheck } from 'lucide-react'
import { useId, useState, type ReactElement, type ReactNode } from 'react'
import type { UseFormRegisterReturn } from 'react-hook-form'
import { Alert } from '@/shared/ui/alert'
import { Button } from '@/shared/ui/button'
import {
  Dialog,
  DialogContent,
  DialogDescription,
  DialogTitle,
  DialogTrigger,
} from '@/shared/ui/dialog'
import { Input } from '@/shared/ui/input'
import type { ProfileInput, Role, UserStatus } from '../data-access/users-api'

import { roleLabel, statusLabel } from './user-labels'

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

export function UserFeedback({
  children,
  success = false,
}: {
  children: ReactNode
  success?: boolean
}) {
  return (
    <Alert
      role={success ? 'status' : 'alert'}
      className={success ? 'bg-clinical-tint' : 'border-destructive/30 [&>svg]:text-destructive'}
    >
      {success ? <CircleCheck aria-hidden="true" /> : <CircleAlert aria-hidden="true" />}
      <div>{children}</div>
    </Alert>
  )
}

export function UserField({
  label,
  registration,
  error,
  type = 'text',
  autoComplete,
}: {
  label: string
  registration: UseFormRegisterReturn
  error?: string
  type?: string
  autoComplete?: string
}) {
  const id = useId()
  return (
    <div className="min-w-0 space-y-1.5">
      <label htmlFor={id} className="block text-sm font-semibold">
        {label}
      </label>
      <Input
        id={id}
        type={type}
        autoComplete={autoComplete}
        aria-invalid={!!error}
        aria-describedby={error ? id + '-error' : undefined}
        {...registration}
      />
      {error && (
        <p id={id + '-error'} role="alert" className="text-sm text-destructive">
          {error}
        </p>
      )}
    </div>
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

export type OperationControls = { close: () => void; setBusy: (busy: boolean) => void }

export function UserDialog({
  trigger,
  title,
  description,
  wide = false,
  children,
}: {
  trigger: ReactElement
  title: string
  description: string
  wide?: boolean
  children: (controls: OperationControls) => ReactNode
}) {
  const [open, setOpen] = useState(false)
  const [busy, setBusy] = useState(false)
  return (
    <Dialog
      open={open}
      onOpenChange={(next) => {
        if (!busy) setOpen(next)
      }}
    >
      <DialogTrigger asChild>{trigger}</DialogTrigger>
      <DialogContent className={wide ? 'w-[min(42rem,calc(100%-2rem))]' : undefined}>
        <DialogTitle>{title}</DialogTitle>
        <DialogDescription>{description}</DialogDescription>
        {open && children({ close: () => setOpen(false), setBusy })}
      </DialogContent>
    </Dialog>
  )
}

export function FormActions({
  close,
  pending,
  label,
}: {
  close: () => void
  pending: boolean
  label: string
}) {
  return (
    <div className="flex flex-wrap justify-end gap-2">
      <Button type="button" variant="outline" onClick={close} disabled={pending}>
        Cancelar
      </Button>
      <Button type="submit" disabled={pending}>
        {pending ? 'Guardando…' : label}
      </Button>
    </div>
  )
}
