import { zodResolver } from '@hookform/resolvers/zod'
import { KeyRound } from 'lucide-react'
import { useState } from 'react'
import { useForm } from 'react-hook-form'
import { Button } from '@/shared/ui/button'
import {
  FormActions,
  FormField,
  OperationDialog,
  OperationFeedback,
  type OperationControls,
} from '@/shared/ui/form-controls'
import { passwordChangeSchema } from '../application/password-policy'
import { useSession } from '../application/session-context'
import { changeOwnPassword, passwordError } from '../data-access/password-api'

export function OwnPasswordDialog() {
  return (
    <OperationDialog
      trigger={
        <Button variant="outline">
          <KeyRound aria-hidden="true" /> Cambiar contraseña
        </Button>
      }
      title="Cambiar mi contraseña"
      description="Confirma el cambio con tu contraseña actual. Identity cerrará todas tus sesiones."
    >
      {(controls) => <PasswordForm {...controls} />}
    </OperationDialog>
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
          await changeOwnPassword(request, { currentPassword, newPassword })
          endChangedSession()
          close()
        } catch (failure) {
          setError(passwordError(failure))
        } finally {
          reset()
          setBusy(false)
        }
      })}
    >
      <fieldset disabled={isSubmitting} className="grid gap-4">
        <FormField
          label="Contraseña actual"
          type="password"
          autoComplete="current-password"
          registration={register('currentPassword')}
          error={errors.currentPassword?.message}
        />
        <FormField
          label="Nueva contraseña"
          type="password"
          autoComplete="new-password"
          registration={register('newPassword')}
          error={errors.newPassword?.message}
        />
        <FormField
          label="Confirmar nueva contraseña"
          type="password"
          autoComplete="new-password"
          registration={register('confirmation')}
          error={errors.confirmation?.message}
        />
      </fieldset>
      {error && <OperationFeedback>{error}</OperationFeedback>}
      <FormActions close={close} pending={isSubmitting} label="Confirmar cambio" />
    </form>
  )
}
