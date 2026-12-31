import { authRoutes } from '../../features/auth/data-access/routes.ts'
import { appointmentRoutes } from '../../features/appointments/data-access/routes.ts'
import { patientRoutes } from '../../features/patients/data-access/routes.ts'
import { userRoutes } from '../../features/users/data-access/routes.ts'

export const proxyContexts = {
  identity: '^/api/v1/(?:auth|users|roles|permissions)(?=/|\\?|$)',
  patient: '^/api/v1/patients(?=/|\\?|$)',
  appointment: '^/api/v1/appointments(?=/|\\?|$)',
  consultation: '^/grpc/consultation(?=/|\\?|$)',
  notification: '^/api/v1/notifications(?=/|\\?|$)',
} as const

export function resolveApiRoute(method: string, requestTarget: string) {
  if (/[\s#\\]/u.test(requestTarget)) return undefined

  const path = requestTarget.split('?', 1)[0]
  const matches = (route: { path: RegExp; methods: string[] }) =>
    route.path.test(path) && route.methods.includes(method)

  const auth = authRoutes.find(matches)
  if (auth) {
    return {
      service: 'identity',
      cookies: auth.cookies,
      csrf: auth.csrf === true,
    } as const
  }

  if (userRoutes.some(matches)) {
    return { service: 'identity', cookies: false, csrf: false } as const
  }

  if (patientRoutes.some(matches)) {
    return { service: 'patient', cookies: false, csrf: false } as const
  }

  if (appointmentRoutes.some(matches)) {
    return { service: 'appointment', cookies: false, csrf: false } as const
  }

  if (method === 'POST' && path.startsWith('/grpc/consultation/')) {
    return { service: 'consultation', cookies: false, csrf: false } as const
  }
  if (/^\/api\/v1\/notifications(?:\/|$)/.test(path)) return { service: 'notification', cookies: false, csrf: false } as const
}
