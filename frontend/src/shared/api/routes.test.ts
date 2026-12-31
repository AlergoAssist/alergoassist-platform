import { describe, expect, it } from 'vitest'
import { resolveApiRoute } from './routes'

const id = '12345678-abcd-4321-8123-123456789abc'

describe('public API routes', () => {
  it.each([
    ['GET', '/api/v1/auth/me', 'identity', true, false],
    ['POST', '/api/v1/auth/login', 'identity', true, true],
    ['POST', '/api/v1/auth/refresh', 'identity', true, true],
    ['POST', '/api/v1/auth/logout', 'identity', true, true],
    ['POST', '/api/v1/auth/logout-all', 'identity', true, true],
    ['PUT', '/api/v1/users/me/password', 'identity', true, false],
    ['POST', '/api/v1/users', 'identity', false, false],
    ['POST', '/api/v1/users/active-directory', 'identity', false, false],
    ['GET', '/api/v1/users/doctors?page=0&size=20', 'identity', false, false],
    ['PATCH', `/api/v1/users/${id}/status`, 'identity', false, false],
    ['PUT', `/api/v1/users/${id}/roles`, 'identity', false, false],
    ['GET', `/api/v1/roles/${id}`, 'identity', false, false],
    ['GET', '/api/v1/permissions', 'identity', false, false],
    ['GET', '/api/v1/patients?search=Fictional%20Sample', 'patient', false, false],
    ['POST', '/api/v1/patients', 'patient', false, false],
    ['POST', '/api/v1/appointments', 'appointment', false, false],
    ['GET', '/api/v1/appointments/patients?search=Test', 'appointment', false, false],
    ['GET', '/api/v1/appointments/' + id + '/history', 'appointment', false, false],
    [
      'DELETE',
      '/api/v1/appointments/schedules/' + id + '/exceptions/' + id,
      'appointment',
      false,
      false,
    ],
    ['PUT', `/api/v1/patients/${id}`, 'patient', false, false],
    ['PATCH', `/api/v1/patients/${id}/status`, 'patient', false, false],
    ['PUT', `/api/v1/patients/${id}/assignment`, 'patient', false, false],
    ['GET', `/api/v1/patients/${id}/assignments`, 'patient', false, false],
    ['GET', '/api/v1/notifications?size=20', 'notification', false, false],
    ['GET', '/api/v1/notifications/unread-count', 'notification', false, false],
    ['PATCH', `/api/v1/notifications/${id}/read`, 'notification', false, false],
    ['PATCH', '/api/v1/notifications/read-all', 'notification', false, false],
    ['GET', '/api/v1/notifications/admin/deliveries?status=RETRYABLE', 'notification', false, false],
    ['POST', `/api/v1/notifications/admin/deliveries/${id}/retry`, 'notification', false, false],
  ])('allows %s %s with the expected transport', (method, target, service, cookies, csrf) => {
    expect(resolveApiRoute(method, target)).toEqual({ service, cookies, csrf })
  })

  it.each([
    ['GET', `/internal/v1/users/${id}/verification`],
    ['GET', '/actuator/health'],
    ['GET', '/v3/api-docs'],
    ['GET', '/api/v1/auth/login'],
    ['DELETE', `/api/v1/patients/${id}`],
    ['DELETE', '/api/v1/appointments/' + id],
    ['GET', '/internal/v1/appointments/patients/' + id + '/display-name'],
    ['GET', '/api/v1/users/unknown'],
    ['GET', '/api/v1/patients-extra'],
    ['GET', '/api/v1/users/../roles'],
    ['GET', '/api/v1/users/%2e%2e/roles'],
    ['GET', '/api/v1/users#fragment'],
    ['GET', '//example.invalid/api/v1/users'],
    ['GET', 'https://example.invalid/api/v1/users'],
  ])('declines %s %s', (method, target) => {
    expect(resolveApiRoute(method, target)).toBeUndefined()
  })
})
