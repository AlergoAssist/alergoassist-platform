import { zodResolver } from '@hookform/resolvers/zod'
import { ArrowLeft, Pencil, ShieldCheck, UserCheck, UserX } from 'lucide-react'
import { useQuery } from '@tanstack/react-query'
import { useState } from 'react'
import { useForm } from 'react-hook-form'
import { Link, useParams } from 'react-router'
import { z } from 'zod'
import { Button } from '@/shared/ui/button'
import { Card } from '@/shared/ui/card'
import { paths } from '@/shared/navigation/paths'
import type { AuthenticatedRequest } from '../../auth/application/web-session'
import { useUserAdministration, userKeys } from '../application/user-administration'
import { profileSchema, roleSelection } from '../application/user-forms'
import {
  userError,
  userIdPattern,
  usersApi,
  UserRequestError,
  type Role,
  type User,
} from '../data-access/users-api'
import {
  FormActions,
  ProfileFields,
  RoleFields,
  UserDialog,
  UserFeedback,
  UserStatusBadge,
  type OperationControls,
} from './user-controls'
import { roleLabel, statusLabel } from './user-labels'

const formatDate = new Intl.DateTimeFormat('es-EC', { dateStyle: 'medium', timeStyle: 'short' })

function lastAccess(value: string | null | undefined) {
  if (!value) return 'Sin ingresos registrados'
  const date = new Date(value)
  return Number.isFinite(date.valueOf()) ? formatDate.format(date) : 'Sin fecha disponible'
}

type ActionProps = {
  user: User
  request: AuthenticatedRequest
  onSaved: (user: User) => void
} & OperationControls

function EditProfile({ user, request, onSaved, setBusy, close }: ActionProps) {
  const [error, setError] = useState('')
  const {
    register,
    handleSubmit,
    formState: { errors, isSubmitting },
  } = useForm({
    resolver: zodResolver(profileSchema),
    defaultValues: {
      firstName: user.firstName,
      lastName: user.lastName,
      username: user.username,
      email: user.email,
    },
  })
  return (
    <form
      noValidate
      className="grid gap-4"
      onSubmit={handleSubmit(async (profile) => {
        setError('')
        setBusy(true)
        try {
          onSaved(await usersApi.update(request, user.id, profile))
          close()
        } catch (failure) {
          setError(userError(failure, 'profile'))
        } finally {
          setBusy(false)
        }
      })}
    >
      <fieldset disabled={isSubmitting}>
        <ProfileFields register={register} errors={errors} />
      </fieldset>
      {error && <UserFeedback>{error}</UserFeedback>}
      <FormActions close={close} pending={isSubmitting} label="Guardar información" />
    </form>
  )
}

function EditRoles({
  user,
  roles,
  request,
  onSaved,
  setBusy,
  close,
}: ActionProps & { roles: Role[] }) {
  const [error, setError] = useState('')
  const {
    register,
    handleSubmit,
    formState: { errors, isSubmitting, isDirty },
  } = useForm({
    resolver: zodResolver(z.object({ roles: roleSelection(user.status === 'ACTIVE' ? 1 : 0) })),
    defaultValues: { roles: user.roles },
  })
  return (
    <form
      className="grid gap-4"
      onSubmit={handleSubmit(async ({ roles: selection }) => {
        setError('')
        setBusy(true)
        try {
          onSaved(await usersApi.replaceRoles(request, user.id, selection))
          close()
        } catch (failure) {
          setError(userError(failure, 'roles'))
        } finally {
          setBusy(false)
        }
      })}
    >
      <fieldset disabled={isSubmitting}>
        <RoleFields roles={roles} registration={register('roles')} error={errors.roles?.message} />
      </fieldset>
      {error && <UserFeedback>{error}</UserFeedback>}
      <div className="flex flex-wrap justify-end gap-2">
        <Button variant="outline" onClick={close} disabled={isSubmitting}>
          Cancelar
        </Button>
        <Button type="submit" disabled={!isDirty || isSubmitting}>
          {isSubmitting ? 'Guardando…' : 'Confirmar roles'}
        </Button>
      </div>
    </form>
  )
}

function ChangeStatus({ user, request, onSaved, setBusy, close }: ActionProps) {
  const [error, setError] = useState('')
  const [pending, setPending] = useState(false)
  const nextStatus = user.status === 'ACTIVE' ? 'INACTIVE' : 'ACTIVE'
  return (
    <form
      className="grid gap-4"
      onSubmit={async (event) => {
        event.preventDefault()
        if (pending) return
        setPending(true)
        setBusy(true)
        setError('')
        try {
          onSaved(await usersApi.changeStatus(request, user.id, nextStatus))
          close()
        } catch (failure) {
          setError(userError(failure, nextStatus === 'ACTIVE' ? 'activate' : 'deactivate'))
        } finally {
          setBusy(false)
          setPending(false)
        }
      }}
    >
      <p className="break-words text-sm">
        Usuario: <strong>{user.username}</strong>
      </p>
      {error && <UserFeedback>{error}</UserFeedback>}
      <FormActions
        close={close}
        pending={pending}
        label={nextStatus === 'ACTIVE' ? 'Confirmar activación' : 'Confirmar desactivación'}
      />
    </form>
  )
}

export function UserDetailPage() {
  const { id = '' } = useParams()
  const { access, roles, request, recordChange, viewerId } = useUserAdministration()
  const [notice, setNotice] = useState('')
  const validId = userIdPattern.test(id)
  const query = useQuery({
    queryKey: userKeys.detail(id),
    enabled: validId,
    queryFn: ({ signal }) => usersApi.detail(request, id, signal),
  })
  const user = query.data
  const isSelf = user?.id === viewerId
  const roleOptions = roles.data?.filter((role) => !isSelf || user?.roles.includes(role.name))

  function saved(user: User, message: string, endsSession = false) {
    recordChange(user, endsSession)
    if (!endsSession || !isSelf) setNotice(message)
  }

  return (
    <div className="space-y-6">
      <Link
        to={paths.users}
        className="inline-flex items-center gap-2 rounded-sm text-sm font-semibold text-primary hover:underline"
      >
        <ArrowLeft className="size-4" aria-hidden="true" /> Volver a usuarios
      </Link>
      <div>
        <h1 className="text-[1.875rem] font-semibold tracking-tight sm:text-4xl">
          Detalle de usuario
        </h1>
        <p className="mt-2 text-sm text-muted-foreground">
          Información, roles y estado de la cuenta.
        </p>
      </div>
      {!validId && <UserFeedback>{userError(new UserRequestError(404))}</UserFeedback>}
      {validId && query.isPending && (
        <p role="status" className="text-sm text-muted-foreground">
          Cargando usuario…
        </p>
      )}
      {query.isError && (
        <UserFeedback>
          {userError(query.error)}{' '}
          {!(query.error instanceof UserRequestError && query.error.status === 404) && (
            <Button variant="outline" className="mt-2" onClick={() => void query.refetch()}>
              Reintentar
            </Button>
          )}
        </UserFeedback>
      )}
      {notice && <UserFeedback success>{notice}</UserFeedback>}
      {user && (
        <>
          <Card className="p-5 sm:p-6">
            <div className="flex flex-wrap items-center gap-3">
              <h2 className="min-w-0 text-xl font-semibold break-words">
                {user.firstName} {user.lastName}
              </h2>
              <UserStatusBadge status={user.status} />
            </div>
            <dl className="mt-4 grid gap-4 sm:grid-cols-2">
              {[
                ['Nombre de usuario', user.username],
                ['Correo electrónico', user.email],
                ['Proveedor', user.authProvider === 'LOCAL' ? 'Cuenta local' : 'Active Directory'],
                ['Roles', user.roles.map(roleLabel).join(', ') || 'Sin roles'],
                ['Último acceso', lastAccess(user.lastLoginAt)],
                ['Estado', statusLabel(user.status)],
              ].map(([label, value]) => (
                <div key={label} className="min-w-0">
                  <dt className="text-sm text-muted-foreground">{label}</dt>
                  <dd className="mt-1 text-sm font-medium break-words">{value}</dd>
                </div>
              ))}
            </dl>
          </Card>

          <div className="flex flex-wrap gap-3">
            {access.update && (
              <UserDialog
                wide
                trigger={
                  <Button variant="outline">
                    <Pencil aria-hidden="true" /> Editar información
                  </Button>
                }
                title="Editar información"
                description="Actualiza los datos de la cuenta."
              >
                {(controls) => (
                  <EditProfile
                    user={user}
                    request={request}
                    onSaved={(next) => saved(next, 'Información actualizada.')}
                    {...controls}
                  />
                )}
              </UserDialog>
            )}
            {access.assignRoles && roleOptions && roleOptions.length > 0 && (
              <UserDialog
                trigger={
                  <Button variant="outline">
                    <ShieldCheck aria-hidden="true" /> Modificar roles
                  </Button>
                }
                title="Modificar roles"
                description="Confirma los roles que conservará la cuenta. Un cambio de roles cierra sus sesiones."
              >
                {(controls) => (
                  <EditRoles
                    user={user}
                    roles={roleOptions}
                    request={request}
                    onSaved={(next) => saved(next, 'Roles actualizados.', true)}
                    {...controls}
                  />
                )}
              </UserDialog>
            )}
            {access.status && (
              <UserDialog
                trigger={
                  <Button variant="outline">
                    {user.status === 'ACTIVE' ? (
                      <UserX aria-hidden="true" />
                    ) : (
                      <UserCheck aria-hidden="true" />
                    )}
                    {user.status === 'ACTIVE' ? 'Desactivar usuario' : 'Activar usuario'}
                  </Button>
                }
                title={user.status === 'ACTIVE' ? 'Desactivar usuario' : 'Activar usuario'}
                description={
                  user.status === 'ACTIVE'
                    ? 'Se impedirá el inicio de sesión y se revocarán las sesiones de esta cuenta.'
                    : 'La cuenta podrá iniciar sesión con sus roles actuales.'
                }
              >
                {(controls) => (
                  <ChangeStatus
                    user={user}
                    request={request}
                    onSaved={(next) =>
                      saved(
                        next,
                        next.status === 'ACTIVE' ? 'Usuario activado.' : 'Usuario desactivado.',
                        next.status === 'INACTIVE',
                      )
                    }
                    {...controls}
                  />
                )}
              </UserDialog>
            )}
          </div>
          {access.assignRoles && access.readRoles && roles.isError && (
            <UserFeedback>
              No se pudo cargar el catálogo para modificar los roles.{' '}
              <Button variant="outline" onClick={() => void roles.refetch()}>
                Reintentar
              </Button>
            </UserFeedback>
          )}
        </>
      )}
    </div>
  )
}
