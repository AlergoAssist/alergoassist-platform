import { zodResolver } from '@hookform/resolvers/zod'
import { UserPlus } from 'lucide-react'
import { useState } from 'react'
import { useForm, useWatch } from 'react-hook-form'
import { Button } from '@/shared/ui/button'
import type { AuthenticatedRequest } from '../../auth/application/web-session'
import { createInput, createSchema } from '../application/user-forms'
import { userError, usersApi, type Role, type User } from '../data-access/users-api'
import {
  FormActions,
  ProfileFields,
  RoleFields,
  UserDialog,
  UserFeedback,
  UserField,
  type OperationControls,
} from './user-controls'

type Props = { roles: Role[]; request: AuthenticatedRequest; onCreated: (user: User) => void }

export function CreateUserDialog(props: Props) {
  return (
    <UserDialog
      wide
      trigger={
        <Button>
          <UserPlus aria-hidden="true" /> Crear usuario
        </Button>
      }
      title="Crear usuario"
      description="Crea una cuenta local o una cuenta vinculada a Active Directory y asigna sus roles."
    >
      {(controls) => <CreateUserForm {...props} {...controls} />}
    </UserDialog>
  )
}

function CreateUserForm({ roles, request, onCreated, close, setBusy }: Props & OperationControls) {
  const [error, setError] = useState('')
  const [confirmed, setConfirmed] = useState(false)
  const {
    register,
    control,
    handleSubmit,
    resetField,
    formState: { errors, isSubmitting },
  } = useForm({
    resolver: zodResolver(createSchema),
    defaultValues: {
      provider: 'LOCAL',
      firstName: '',
      lastName: '',
      username: '',
      email: '',
      directoryAccount: '',
      password: '',
      roles: [],
    },
  })
  const provider = useWatch({ control, name: 'provider' })

  return (
    <form
      className="mt-2 grid gap-4"
      noValidate
      onSubmit={handleSubmit(async (data) => {
        setError('')
        if (!confirmed) {
          setError('Confirma la creación de la cuenta y la asignación de roles.')
          return
        }
        setBusy(true)
        try {
          const user = await usersApi.create(request, createInput(data))
          onCreated(user)
          close()
        } catch (failure) {
          setError(userError(failure, data.provider === 'LOCAL' ? 'create' : 'directory'))
        } finally {
          resetField('password')
          setBusy(false)
        }
      })}
    >
      <fieldset disabled={isSubmitting} className="grid gap-4">
        <label className="grid gap-1.5 text-sm font-semibold">
          Tipo de cuenta
          <select
            className="h-11 rounded-lg border border-input bg-card px-3 font-normal"
            {...register('provider', { onChange: () => resetField('password') })}
          >
            <option value="LOCAL">Cuenta local</option>
            <option value="ACTIVE_DIRECTORY">Vincular con Active Directory</option>
          </select>
        </label>
        <ProfileFields register={register} errors={errors} />
        {provider === 'LOCAL' ? (
          <UserField
            label="Contraseña inicial"
            type="password"
            autoComplete="new-password"
            registration={register('password')}
            error={errors.password?.message}
          />
        ) : (
          <UserField
            label="Cuenta de Active Directory"
            registration={register('directoryAccount')}
            error={errors.directoryAccount?.message}
          />
        )}
        <RoleFields roles={roles} registration={register('roles')} error={errors.roles?.message} />
        <label className="flex items-start gap-2 text-sm">
          <input
            type="checkbox"
            className="mt-0.5 size-4 shrink-0 accent-primary"
            checked={confirmed}
            onChange={(event) => setConfirmed(event.target.checked)}
          />
          Confirmo la creación de esta cuenta y los roles seleccionados.
        </label>
      </fieldset>
      {error && <UserFeedback>{error}</UserFeedback>}
      <FormActions close={close} pending={isSubmitting} label="Confirmar creación" />
    </form>
  )
}
