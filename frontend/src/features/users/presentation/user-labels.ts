import type { UserStatus } from '../data-access/users-api'

export { roleLabel } from '../../auth/application/role-label'

export function statusLabel(status: UserStatus) {
  return status === 'ACTIVE' ? 'Activo' : 'Inactivo'
}
