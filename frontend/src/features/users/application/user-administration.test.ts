import { describe, expect, it, vi } from 'vitest'
import { passwordChangeSchema } from '../../auth/application/password-policy'
import {
  changeOwnPassword,
  passwordError,
  PasswordChangeError,
} from '../../auth/data-access/password-api'
import { createInput, createSchema, profileSchema, roleSelection } from './user-forms'
import { userAdministrationAccess } from './user-administration'
import { userError, UserRequestError, userSearch, usersApi } from '../data-access/users-api'

const fictional = {
  firstName: ' Ada ',
  lastName: ' Demo ',
  email: ' ADA@EXAMPLE.INVALID ',
  username: ' ADA.DEMO ',
}
const directory = {
  ...fictional,
  provider: 'ACTIVE_DIRECTORY' as const,
  roles: ['DOCTOR'],
  directoryAccount: ' ada@example.invalid ',
  password: 'fixture-local-value',
}

describe('user administration rules', () => {
  it('normalizes the profile and honors the backend username contract', () => {
    expect(profileSchema.parse(fictional)).toEqual({
      firstName: 'Ada',
      lastName: 'Demo',
      email: 'ada@example.invalid',
      username: 'ada.demo',
    })
    expect(profileSchema.safeParse({ ...fictional, username: 'Ada / demo' }).success).toBe(false)
  })

  it('accepts empty role sets only when the account rules allow them', () => {
    expect(roleSelection(0).parse([])).toEqual([])
    expect(roleSelection(1).safeParse([]).success).toBe(false)
    expect(roleSelection(1).safeParse(['A', 'B', 'C', 'D', 'E']).success).toBe(false)
  })

  it('uses only the matching credential model for each provider', async () => {
    const input = createInput(createSchema.parse(directory))
    expect(input).toMatchObject({
      provider: 'ACTIVE_DIRECTORY',
      directoryAccount: 'ada@example.invalid',
    })
    expect(input).not.toHaveProperty('password')
    const send = vi.fn().mockResolvedValue(new Response(null, { status: 503 }))
    await expect(usersApi.create(send, input)).rejects.toHaveProperty('status', 503)
    expect(send.mock.calls[0][0]).toBe('/api/v1/users/active-directory')
    expect(send.mock.calls[0][1].json).not.toHaveProperty('provider')
    expect(
      createSchema.safeParse({ ...directory, provider: 'LOCAL', password: 'fixture-short' })
        .success,
    ).toBe(false)
  })

  it('uses the authenticated self-service password route and handles incorrect credentials', async () => {
    expect(
      passwordChangeSchema.safeParse({
        currentPassword: 'old-fixture',
        newPassword: 'fixture-long-replacement',
        confirmation: 'fixture-other-value',
      }).success,
    ).toBe(false)
    const send = vi.fn().mockResolvedValue(new Response(null, { status: 401 }))
    const credentials = { currentPassword: 'old-fixture', newPassword: 'fixture-long-replacement' }
    await expect(changeOwnPassword(send, credentials)).rejects.toBeInstanceOf(PasswordChangeError)
    expect(send).toHaveBeenCalledWith('/api/v1/users/me/password', {
      method: 'PUT',
      json: credentials,
    })
    expect(passwordError(new PasswordChangeError(401))).toContain('contraseña actual')
  })

  it('maps administration validation and activation failures', () => {
    expect(userError(new UserRequestError(422))).toContain('Revisa los datos')
    expect(userError(new UserRequestError(409), 'activate')).toContain('al menos un rol')
  })

  it('requires administrative role and each relevant write permission', () => {
    expect(
      userAdministrationAccess(['DOCTOR'], ['USER_CREATE', 'USER_UPDATE', 'ROLE_ASSIGN']).create,
    ).toBe(false)
    expect(userAdministrationAccess(['ADMIN'], ['USER_CREATE']).create).toBe(false)
    const access = userAdministrationAccess(['ADMIN'], ['USER_CREATE', 'ROLE_ASSIGN', 'ROLE_READ'])
    expect(access).toMatchObject({
      create: true,
      update: false,
      status: false,
      assignRoles: true,
      readRoles: true,
      readPermissions: false,
    })
  })

  it('encodes only the supported directory filters', () => {
    const filters = {
      page: 0,
      size: 10,
      role: 'DOCTOR',
      status: 'ACTIVE' as const,
      search: ' Ada & Demo ',
    }
    expect(Object.fromEntries(new URLSearchParams(userSearch(filters)))).toEqual({
      page: '0',
      size: '10',
      role: 'DOCTOR',
      status: 'ACTIVE',
      search: 'Ada & Demo',
    })
  })
})
