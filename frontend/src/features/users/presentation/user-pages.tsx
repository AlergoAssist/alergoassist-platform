import { useQuery } from '@tanstack/react-query'
import { ChevronLeft, ChevronRight, Search } from 'lucide-react'
import { useState, type FormEvent } from 'react'
import { generatePath, Link } from 'react-router'
import { paths } from '@/shared/navigation/paths'
import { Button } from '@/shared/ui/button'
import { Card } from '@/shared/ui/card'
import { Input } from '@/shared/ui/input'
import { Table, TableCell, TableHead } from '@/shared/ui/table'
import { useUserAdministration, userKeys } from '../application/user-administration'
import { userError, usersApi, type User, type UserFilters } from '../data-access/users-api'
import { CreateUserDialog } from './create-user'
import { UserCatalog } from './user-catalog'
import { UserFeedback, UserStatusBadge } from './user-controls'
import { roleLabel } from './user-labels'

export { UserDetailPage } from './user-details'

const baseFilters: UserFilters = { search: '', status: '', role: '', page: 0, size: 20 }
const selectClass = 'h-11 w-full rounded-lg border border-input bg-card px-3 text-sm font-normal'

export function UsersPage() {
  const [filters, setFilters] = useState(baseFilters)
  const [notice, setNotice] = useState('')
  const { request, access, roles, recordChange } = useUserAdministration()
  const users = useQuery({
    queryKey: [...userKeys.lists, filters],
    queryFn: ({ signal }) => usersApi.list(request, filters, signal),
  })
  const data = users.data
  const canReadCatalog = access.readRoles || access.readPermissions
  const lastPage = data
    ? Math.min(10000, Math.max(0, Math.ceil(data.totalElements / data.size) - 1))
    : 0

  function applyFilters(event: FormEvent<HTMLFormElement>) {
    event.preventDefault()
    const form = new FormData(event.currentTarget)
    const status = form.get('status')
    setFilters({
      search: String(form.get('search') ?? '').trim(),
      role: access.readRoles ? String(form.get('role') ?? '') : '',
      status: status === 'ACTIVE' || status === 'INACTIVE' ? status : '',
      size: Number(form.get('size') ?? 20),
      page: 0,
    })
  }

  function created(user: User) {
    recordChange(user)
    setNotice('Usuario creado. Puedes abrir su perfil o seguir consultando el directorio.')
  }

  return (
    <div className="space-y-6">
      <div className="flex flex-wrap items-start justify-between gap-4">
        <div>
          <h1 className="text-[1.875rem] font-semibold tracking-tight sm:text-4xl">Usuarios</h1>
          <p className="mt-2 text-sm text-muted-foreground">
            Directorio de cuentas del personal del centro.
          </p>
        </div>
        <div className="flex flex-wrap gap-2">
          {canReadCatalog && (
            <UserCatalog
              roles={roles.data}
              readPermissions={access.readPermissions}
              request={request}
            />
          )}
          {access.create && roles.data?.length ? (
            <CreateUserDialog roles={roles.data} request={request} onCreated={created} />
          ) : null}
        </div>
      </div>
      {notice && <UserFeedback success>{notice}</UserFeedback>}
      {access.readRoles && roles.isError && (
        <UserFeedback>
          No se pudo cargar el catálogo de roles.{' '}
          <Button variant="outline" onClick={() => void roles.refetch()}>
            Reintentar catálogo
          </Button>
        </UserFeedback>
      )}

      <Card className="p-4 sm:p-5">
        <form
          aria-label="Filtros de usuarios"
          onSubmit={applyFilters}
          className="grid items-end gap-3 sm:grid-cols-2 xl:grid-cols-[minmax(12rem,1fr)_minmax(8rem,auto)_minmax(9rem,auto)_minmax(7rem,auto)_auto]"
        >
          <label className="grid gap-1.5 text-sm font-semibold">
            Buscar usuarios
            <Input name="search" placeholder="Nombre, usuario o correo" maxLength={254} />
          </label>
          <label className="grid gap-1.5 text-sm font-semibold">
            Estado
            <select className={selectClass} name="status" defaultValue="">
              <option value="">Todos los estados</option>
              <option value="ACTIVE">Activo</option>
              <option value="INACTIVE">Inactivo</option>
            </select>
          </label>
          {access.readRoles && roles.data && (
            <label className="grid gap-1.5 text-sm font-semibold">
              Filtrar por rol
              <select className={selectClass} name="role" defaultValue="">
                <option value="">Todos los roles</option>
                {roles.data.map((role) => (
                  <option key={role.id} value={role.name}>
                    {roleLabel(role.name)}
                  </option>
                ))}
              </select>
            </label>
          )}
          <label className="grid gap-1.5 text-sm font-semibold">
            Por página
            <select className={selectClass} name="size" defaultValue={baseFilters.size}>
              <option value={10}>10</option>
              <option value={20}>20</option>
              <option value={50}>50</option>
            </select>
          </label>
          <Button type="submit" className="min-h-11">
            <Search aria-hidden="true" /> Aplicar filtros
          </Button>
        </form>
      </Card>

      {users.isPending && (
        <p role="status" className="text-sm text-muted-foreground">
          Cargando usuarios…
        </p>
      )}
      {users.isError && (
        <UserFeedback>
          {userError(users.error)}{' '}
          <Button variant="outline" onClick={() => void users.refetch()}>
            Reintentar
          </Button>
        </UserFeedback>
      )}
      {data && (
        <Card className="overflow-hidden">
          {data.content.length === 0 ? (
            <p role="status" className="p-5 text-sm text-muted-foreground">
              No hay usuarios que coincidan con los filtros.
            </p>
          ) : (
            <Table aria-label="Directorio de usuarios">
              <thead>
                <tr>
                  <TableHead>Usuario</TableHead>
                  <TableHead>Roles</TableHead>
                  <TableHead>Estado</TableHead>
                  <TableHead>Proveedor</TableHead>
                </tr>
              </thead>
              <tbody className="divide-y divide-border">
                {data.content.map((user) => (
                  <tr key={user.id}>
                    <TableCell>
                      <Link
                        to={generatePath(paths.userDetail, { id: user.id })}
                        className="font-semibold text-primary underline decoration-transparent underline-offset-4 hover:decoration-current focus-visible:decoration-current"
                      >
                        {user.firstName} {user.lastName}
                      </Link>
                      <span className="mt-1 block text-xs break-words text-muted-foreground">
                        {user.username}
                      </span>
                    </TableCell>
                    <TableCell>{user.roles.map(roleLabel).join(', ') || 'Sin roles'}</TableCell>
                    <TableCell>
                      <UserStatusBadge status={user.status} />
                    </TableCell>
                    <TableCell>
                      {user.authProvider === 'LOCAL' ? 'Local' : 'Active Directory'}
                    </TableCell>
                  </tr>
                ))}
              </tbody>
            </Table>
          )}
          <div className="flex flex-wrap items-center justify-between gap-3 border-t px-4 py-3">
            <p aria-live="polite" className="text-sm text-muted-foreground">
              {data.totalElements} {data.totalElements === 1 ? 'usuario' : 'usuarios'} · Página{' '}
              {data.page + 1}
            </p>
            <nav aria-label="Paginación del directorio" className="flex gap-2">
              <Button
                variant="outline"
                disabled={data.page === 0}
                onClick={() =>
                  setFilters({ ...filters, page: Math.max(0, Math.min(lastPage, data.page - 1)) })
                }
              >
                <ChevronLeft aria-hidden="true" /> Anterior
              </Button>
              <Button
                variant="outline"
                disabled={data.page >= lastPage}
                onClick={() => setFilters({ ...filters, page: data.page + 1 })}
              >
                Siguiente <ChevronRight aria-hidden="true" />
              </Button>
            </nav>
          </div>
        </Card>
      )}
    </div>
  )
}
