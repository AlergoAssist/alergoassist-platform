import { useQuery } from '@tanstack/react-query'
import { Shield } from 'lucide-react'
import { Button } from '@/shared/ui/button'
import type { AuthenticatedRequest } from '../../auth/application/web-session'
import { userKeys } from '../application/user-administration'
import { userError, usersApi, type Role } from '../data-access/users-api'
import { UserDialog, UserFeedback } from './user-controls'
import { roleLabel } from './user-labels'

type Props = { roles?: Role[]; readPermissions: boolean; request: AuthenticatedRequest }

export function UserCatalog({ roles, readPermissions, request }: Props) {
  return (
    <UserDialog
      wide
      trigger={
        <Button variant="outline">
          <Shield aria-hidden="true" /> Roles y permisos
        </Button>
      }
      title="Roles y permisos"
      description="Consulta los roles y permisos definidos en Identity."
    >
      {() => <CatalogContent roles={roles} readPermissions={readPermissions} request={request} />}
    </UserDialog>
  )
}

function CatalogContent({ roles, readPermissions, request }: Props) {
  const permissions = useQuery({
    queryKey: userKeys.permissions,
    enabled: readPermissions,
    queryFn: ({ signal }) => usersApi.permissions(request, signal),
  })
  return (
    <div className="space-y-4">
      {roles && (
        <ul className="divide-y rounded-lg border">
          {roles.map((role) => (
            <li key={role.id} className="px-4 py-3">
              <p className="text-sm font-semibold">{roleLabel(role.name)}</p>
              <p className="mt-1 text-xs break-words text-muted-foreground">
                {role.permissions.join(' · ')}
              </p>
            </li>
          ))}
        </ul>
      )}
      {readPermissions && permissions.isPending && (
        <p role="status" className="text-sm text-muted-foreground">
          Cargando permisos…
        </p>
      )}
      {permissions.isError && <UserFeedback>{userError(permissions.error)}</UserFeedback>}
      {permissions.data && (
        <ul aria-label="Permisos disponibles" className="flex flex-wrap gap-2">
          {permissions.data.map((permission) => (
            <li key={permission.id} className="rounded-md bg-muted px-2 py-1 text-xs">
              {permission.code}
            </li>
          ))}
        </ul>
      )}
    </div>
  )
}
