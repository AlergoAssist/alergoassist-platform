import { describe, expect, it } from 'vitest'
import { workspaceAccess } from './permissions'

describe('workspace access', () => {
  it.each([
    ['ADMIN', ['USER_READ', 'USER_CREATE', 'ROLE_ASSIGN', 'DOCTOR_LIST'], true, false],
    [
      'ASSISTANT',
      ['PATIENT_READ', 'PATIENT_CREATE', 'PATIENT_UPDATE', 'PATIENT_ASSIGN'],
      false,
      true,
    ],
    ['DOCTOR', ['PATIENT_READ'], false, true],
    ['NURSE', ['PATIENT_READ'], false, true],
    ['ADMIN', ['PATIENT_READ'], false, false],
    ['ASSISTANT', [], false, false],
  ] as const)('applies effective permissions for %s', (role, permissions, users, patients) => {
    expect(workspaceAccess([role], permissions)).toEqual({ users, patients })
  })

  it('combines explicitly assigned clinical and administrative access', () => {
    expect(workspaceAccess(['ADMIN', 'DOCTOR'], ['USER_READ', 'PATIENT_READ'])).toEqual({
      users: true,
      patients: true,
    })
  })
})
