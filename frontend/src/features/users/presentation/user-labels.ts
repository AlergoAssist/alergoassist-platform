import type { UserStatus } from '../data-access/users-api'

const roleLabels: Record<string, string> = {
  ADMIN: 'Administración',
  ASSISTANT: 'Asistencia clínica',
  DOCTOR: 'Especialista',
  NURSE: 'Enfermería',
}

export function roleLabel(role: string) {
  return roleLabels[role] ?? role
}

export function statusLabel(status: UserStatus) {
  return status === 'ACTIVE' ? 'Activo' : 'Inactivo'
}
