import { z } from 'zod'
import type { CreateUserInput } from '../data-access/users-api'

const personName = z
  .string()
  .trim()
  .min(1, 'Completa este campo.')
  .max(100, 'Usa hasta 100 caracteres.')
export const profileSchema = z.object({
  firstName: personName,
  lastName: personName,
  email: z
    .string()
    .trim()
    .toLowerCase()
    .max(254, 'Usa hasta 254 caracteres.')
    .regex(/^[^@\s]+@[^@\s]+$/, 'Escribe un correo válido.'),
  username: z
    .string()
    .trim()
    .toLowerCase()
    .regex(
      /^[a-z0-9][a-z0-9._-]{0,99}$/,
      'Usa hasta 100 caracteres: letras, números, puntos, guiones o guiones bajos. Empieza con una letra o un número.',
    ),
})

export const roleSelection = (minimum: number) =>
  z
    .array(z.string().min(1).max(50))
    .min(minimum, 'Selecciona al menos un rol.')
    .max(4, 'Selecciona hasta cuatro roles.')

const password = z
  .string()
  .min(15, 'Usa al menos 15 caracteres.')
  .max(128, 'Usa hasta 128 caracteres.')
  .refine((value) => value.trim().length > 0, 'Escribe una contraseña.')

export const createSchema = profileSchema
  .extend({
    provider: z.enum(['LOCAL', 'ACTIVE_DIRECTORY']),
    roles: roleSelection(1),
    password: z.string(),
    directoryAccount: z.string().trim(),
  })
  .superRefine((input, context) => {
    const field = input.provider === 'LOCAL' ? 'password' : 'directoryAccount'
    const validator =
      field === 'password'
        ? password
        : z
            .string()
            .min(1, 'Escribe la cuenta de directorio.')
            .max(254, 'Usa hasta 254 caracteres.')
    const result = validator.safeParse(input[field])
    if (!result.success)
      context.addIssue({ code: 'custom', path: [field], message: result.error.issues[0].message })
  })

export function createInput(input: z.infer<typeof createSchema>): CreateUserInput {
  const { provider, password, directoryAccount, ...profile } = input
  return provider === 'LOCAL'
    ? { ...profile, provider, password }
    : { ...profile, provider, directoryAccount }
}

export const passwordChangeSchema = z
  .object({
    currentPassword: z
      .string()
      .max(128, 'Usa hasta 128 caracteres.')
      .refine((value) => value.trim().length > 0, 'Escribe tu contraseña actual.'),
    newPassword: password,
    confirmation: z.string(),
  })
  .refine((input) => input.newPassword === input.confirmation, {
    path: ['confirmation'],
    message: 'Las contraseñas no coinciden.',
  })
