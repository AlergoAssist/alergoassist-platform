import type { AuthenticatedRequest } from '../application/web-session'
import { IdentityError } from './identity-api'
import { ownPasswordPath } from './routes'

export class PasswordChangeError extends Error {
  constructor(readonly status: number) {
    super('Password change failed')
  }
}

export async function changeOwnPassword(
  send: AuthenticatedRequest,
  input: { currentPassword: string; newPassword: string },
) {
  const response = await send(ownPasswordPath, { method: 'PUT', json: input })
  if (response.status !== 204) throw new PasswordChangeError(response.status)
}

export function passwordError(error: unknown) {
  if (
    (error instanceof PasswordChangeError && error.status === 401) ||
    (error instanceof IdentityError && error.issue === 'unauthorized')
  )
    return 'Verifica la contraseña actual. Si tu sesión venció, vuelve a iniciar sesión.'
  if (error instanceof PasswordChangeError) {
    if (error.status === 400 || error.status === 422)
      return 'Revisa los datos ingresados. El servicio rechazó la solicitud.'
    if (error.status === 403) return 'Tu cuenta no tiene permiso para realizar esta operación.'
    if (error.status === 429)
      return 'Hay demasiadas solicitudes. Espera un momento y vuelve a intentarlo.'
  }
  return 'No se pudo confirmar el cambio de contraseña. Vuelve a intentarlo.'
}
