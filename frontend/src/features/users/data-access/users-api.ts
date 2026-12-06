import { z } from 'zod'
import type { AuthenticatedRequest } from '../../auth/application/web-session'
import { IdentityError } from '../../auth/data-access/identity-api'
import { ownPasswordPath } from '../../auth/data-access/routes'
import { uuidPattern } from '../../../shared/api/identifiers'

const usersPath = '/api/v1/users'
export const userIdPattern = new RegExp('^' + uuidPattern + '$')
const statusSchema = z.enum(['ACTIVE', 'INACTIVE'])
const userSchema = z.object({
  id: z.string().regex(userIdPattern),
  firstName: z.string(),
  lastName: z.string(),
  email: z.string(),
  username: z.string(),
  authProvider: z.enum(['LOCAL', 'ACTIVE_DIRECTORY']),
  status: statusSchema,
  roles: z.array(z.string()),
  lastLoginAt: z.string().nullish(),
  createdAt: z.string(),
  updatedAt: z.string(),
})
const pageSchema = z.object({
  content: z.array(userSchema),
  page: z.number().int().nonnegative(),
  size: z.number().int().positive(),
  totalElements: z.number().int().nonnegative(),
})
const roleSchema = z.object({
  id: z.string().regex(userIdPattern),
  name: z.string(),
  description: z.string(),
  permissions: z.array(z.string()),
})
const permissionSchema = z.object({ id: z.string(), code: z.string(), description: z.string() })

export type User = z.infer<typeof userSchema>
export type UserStatus = z.infer<typeof statusSchema>
export type Role = z.infer<typeof roleSchema>
export type ProfileInput = Pick<User, 'firstName' | 'lastName' | 'email' | 'username'>
export type CreateUserInput = ProfileInput & { roles: string[] } & (
    | { provider: 'LOCAL'; password: string }
    | { provider: 'ACTIVE_DIRECTORY'; directoryAccount: string }
  )
export type UserFilters = {
  search: string
  role: string
  status: UserStatus | ''
  page: number
  size: number
}

export class UserRequestError extends Error {
  constructor(readonly status: number) {
    super('Identity user administration request failed')
  }
}

export function userError(
  error: unknown,
  operation?: 'create' | 'directory' | 'profile' | 'roles' | 'activate' | 'deactivate' | 'password',
) {
  const status =
    error instanceof UserRequestError
      ? error.status
      : error instanceof IdentityError && error.issue === 'unauthorized'
        ? 401
        : 0
  if (status === 400 || status === 422) {
    if (operation === 'directory')
      return 'Revisa los datos y comprueba que la cuenta del directorio esté habilitada.'
    if (operation === 'activate')
      return 'Revisa que la cuenta tenga al menos un rol antes de activarla.'
    return 'Revisa los datos ingresados. El servicio rechazó la solicitud.'
  }
  if (status === 401) {
    return operation === 'password'
      ? 'Verifica la contraseña actual. Si tu sesión venció, vuelve a iniciar sesión.'
      : 'La sesión cambió. Si sigues conectado, vuelve a intentar la operación.'
  }
  if (status === 403) return 'Tu cuenta no tiene permiso para realizar esta operación.'
  if (status === 404) return 'No se encontró el usuario solicitado.'
  if (status === 409) {
    if (operation === 'activate')
      return 'Revisa que la cuenta tenga al menos un rol antes de activarla.'
    return operation === 'create' || operation === 'directory' || operation === 'profile'
      ? 'El nombre de usuario, el correo o la cuenta de directorio ya están en uso.'
      : 'El cambio entra en conflicto con el estado actual de la cuenta. Debe conservarse un administrador local activo.'
  }
  if (status === 429) return 'Hay demasiadas solicitudes. Espera un momento y vuelve a intentarlo.'
  if (operation === 'directory' && status === 503)
    return 'Active Directory no está disponible en este entorno.'
  return 'No se pudo obtener una respuesta válida del servicio de identidad. Vuelve a intentarlo.'
}

function requireStatus(response: Response, expected: number) {
  if (response.status !== expected) throw new UserRequestError(response.status)
}

async function read<T>(response: Response, schema: z.ZodType<T>, expected = 200) {
  requireStatus(response, expected)
  try {
    const result = schema.safeParse(await response.json())
    if (result.success) return result.data
  } catch {
    // Keep backend response bodies out of UI errors and logs.
  }
  throw new UserRequestError(502)
}

function userPath(id: string) {
  if (!userIdPattern.test(id)) throw new UserRequestError(404)
  return usersPath + '/' + id
}

export function userSearch(filters: UserFilters) {
  const params = new URLSearchParams({ page: String(filters.page), size: String(filters.size) })
  if (filters.search.trim()) params.set('search', filters.search.trim())
  if (filters.status) params.set('status', filters.status)
  if (filters.role) params.set('role', filters.role)
  return params.toString()
}

export const usersApi = {
  async list(send: AuthenticatedRequest, filters: UserFilters, signal: AbortSignal) {
    return read(await send(usersPath + '?' + userSearch(filters), { signal }), pageSchema)
  },
  async detail(send: AuthenticatedRequest, id: string, signal: AbortSignal) {
    return read(await send(userPath(id), { signal }), userSchema)
  },
  async roles(send: AuthenticatedRequest, signal: AbortSignal) {
    return read(await send('/api/v1/roles', { signal }), z.array(roleSchema))
  },
  async permissions(send: AuthenticatedRequest, signal: AbortSignal) {
    return read(await send('/api/v1/permissions', { signal }), z.array(permissionSchema))
  },
  async create(send: AuthenticatedRequest, input: CreateUserInput) {
    const { provider, ...body } = input
    const path = provider === 'LOCAL' ? usersPath : usersPath + '/active-directory'
    return read(await send(path, { method: 'POST', json: body }), userSchema, 201)
  },
  async update(send: AuthenticatedRequest, id: string, profile: ProfileInput) {
    return read(await send(userPath(id), { method: 'PUT', json: profile }), userSchema)
  },
  async replaceRoles(send: AuthenticatedRequest, id: string, roles: string[]) {
    return read(await send(userPath(id) + '/roles', { method: 'PUT', json: { roles } }), userSchema)
  },
  async changeStatus(send: AuthenticatedRequest, id: string, status: UserStatus) {
    return read(
      await send(userPath(id) + '/status', { method: 'PATCH', json: { status } }),
      userSchema,
    )
  },
  async changeOwnPassword(
    send: AuthenticatedRequest,
    input: { currentPassword: string; newPassword: string },
  ) {
    requireStatus(await send(ownPasswordPath, { method: 'PUT', json: input }), 204)
  },
}
