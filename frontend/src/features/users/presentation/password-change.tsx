import { zodResolver } from '@hookform/resolvers/zod'
import { KeyRound } from 'lucide-react'
import { useState } from 'react'
import { useForm } from 'react-hook-form'
import { Button } from '@/shared/ui/button'
import { useSession } from '../../auth/application/session-context'
import { passwordChangeSchema } from '../application/user-forms'
import { userError, usersApi } from '../data-access/users-api'
import {
  FormActions,
  UserDialog,
  UserFeedback,
  UserField,
  type OperationControls,
} from './user-controls'

export function OwnPasswordDialog() {
  return (
    <UserDialog
      trigger={
        <Button variant="outline">
          <KeyRound aria-hidden="true" /> Cambiar contraseña
        </Button>
      }
      title="Cambiar mi contraseña"
      description="Confirma el cambio con tu contraseña actual. Identity cerrará todas tus sesiones."
    >
      {(controls) => <PasswordForm {...controls} />}
    </UserDialog>
  )
}

function PasswordForm({ close, setBusy }: OperationControls) {
  const { request, endChangedSession } = useSession()
  const [error, setError] = useState('')
  const {
    register,
    handleSubmit,
    reset,
    formState: { errors, isSubmitting },
  } = useForm({
    resolver: zodResolver(passwordChangeSchema),
    defaultValues: { currentPassword: '', newPassword: '', confirmation: '' },
  })

  return (
    <form
      noValidate
      className="grid gap-4"
      onSubmit={handleSubmit(async ({ currentPassword, newPassword }) => {
        setBusy(true)
        setError('')
        try {
          await usersApi.changeOwnPassword(request, { currentPassword, newPassword })
          endChangedSession()
          close()
        } catch (failure) {
          setError(userError(failure, 'password'))
        } finally {
          reset()
          setBusy(false)
        }
      })}
    >
      <fieldset disabled={isSubmitting} className="grid gap-4">
        <UserField
          label="Contraseña actual"
          type="password"
          autoComplete="current-password"
          registration={register('currentPassword')}
          error={errors.currentPassword?.message}
        />
        <UserField
          label="Nueva contraseña"
          type="password"
          autoComplete="new-password"
          registration={register('newPassword')}
          error={errors.newPassword?.message}
        />
        <UserField
          label="Confirmar nueva contraseña"
          type="password"
          autoComplete="new-password"
          registration={register('confirmation')}
          error={errors.confirmation?.message}
        />
      </fieldset>
      {error && <UserFeedback>{error}</UserFeedback>}
      <FormActions close={close} pending={isSubmitting} label="Confirmar cambio" />
    </form>
  )
}
