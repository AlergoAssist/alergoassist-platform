import { z } from 'zod'

export const newPasswordSchema = z
  .string()
  .min(15, 'Usa al menos 15 caracteres.')
  .max(128, 'Usa hasta 128 caracteres.')
  .refine((value) => value.trim().length > 0, 'Escribe una contraseña.')

export const passwordChangeSchema = z
  .object({
    currentPassword: z
      .string()
      .max(128, 'Usa hasta 128 caracteres.')
      .refine((value) => value.trim().length > 0, 'Escribe tu contraseña actual.'),
    newPassword: newPasswordSchema,
    confirmation: z.string(),
  })
  .refine((input) => input.newPassword === input.confirmation, {
    path: ['confirmation'],
    message: 'Las contraseñas no coinciden.',
  })
