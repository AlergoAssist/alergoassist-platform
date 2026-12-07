export type Capabilities = { users: boolean; patients: boolean }

export function workspaceAccess(
  roles: readonly string[],
  permissions: readonly string[],
): Capabilities {
  return {
    users: permissions.includes('USER_READ'),
    patients:
      permissions.includes('PATIENT_READ') &&
      roles.some((role) => role === 'ASSISTANT' || role === 'DOCTOR' || role === 'NURSE'),
  }
}
