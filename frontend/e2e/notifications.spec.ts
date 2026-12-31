import { expect, test, type Page } from '@playwright/test'

const userId = '00000000-0000-4000-8000-000000000055'
const firstId = '00000000-0000-4000-8000-000000000061'
const secondId = '00000000-0000-4000-8000-000000000062'

test.use({ trace: 'off', screenshot: 'off', video: 'off' })

async function mockSession(page: Page, role = 'DOCTOR') {
  const claims = Buffer.from(
    JSON.stringify({
      sub: userId,
      sid: 'synthetic-session',
      token_use: 'access',
      roles: [role],
      permissions: [],
    }),
  ).toString('base64url')
  await page.route('**/api/v1/auth/me', async (route) => {
    if (!route.request().headers().authorization) {
      return route.fulfill({ status: 401, headers: { 'X-CSRF-Token': 'synthetic-csrf' }, json: {} })
    }
    return route.fulfill({
      json: {
        id: userId,
        firstName: 'Synthetic',
        lastName: 'Actor',
        username: 'synthetic',
        email: 'synthetic@example.test',
        authProvider: 'LOCAL',
        status: 'ACTIVE',
        roles: [role],
      },
    })
  })
  await page.route('**/api/v1/auth/refresh', (route) =>
    route.fulfill({
      json: {
        accessToken: 'fixture.' + claims + '.signature',
        tokenType: 'Bearer',
        accessExpiresAt: new Date(Date.now() + 600_000).toISOString(),
        sessionExpiresAt: new Date(Date.now() + 3_600_000).toISOString(),
      },
    }),
  )
}

function mockNotifications(page: Page) {
  let unreadCount = 2
  let readIds: string[] = []
  let markAll = false
  let retryCount = 0
  const notifications = [
    {
      id: firstId,
      type: 'APPOINTMENT_REMINDER',
      title: 'Recordatorio de cita',
      body: 'Tienes una cita próxima.',
      createdAt: '2035-01-01T10:00:00Z',
      readAt: null,
    },
    {
      id: secondId,
      type: 'SYSTEM',
      title: 'Nueva asignación',
      body: 'Se te asignó un paciente.',
      createdAt: '2035-01-01T09:00:00Z',
      readAt: null,
    },
  ]

  return {
    notifications,
    page,
    getState: () => ({ unreadCount, readIds, markAll, retryCount }),
    markOneRead: (id: string) => {
      readIds = [...readIds, id]
      unreadCount = Math.max(0, unreadCount - 1)
    },
    markAllRead: () => {
      markAll = true
      unreadCount = 0
    },
    retry: () => {
      retryCount += 1
    },
  }
}

async function routeNotificationApi(page: Page, role: string) {
  const state = mockNotifications(page)
  await page.route('**/api/v1/notifications**', async (route) => {
    const request = route.request()
    const url = new URL(request.url())
    const path = url.pathname
    if (path.endsWith('/unread-count')) return route.fulfill({ json: { unreadCount: state.getState().unreadCount } })
    if (path.endsWith('/read-all') && request.method() === 'PATCH') {
      state.markAllRead()
      return route.fulfill({ status: 204 })
    }
    if (path.endsWith('/read') && request.method() === 'PATCH') {
      const id = path.split('/').at(-2) ?? ''
      state.markOneRead(id)
      return route.fulfill({ status: 204 })
    }
    if (path.includes('/admin/deliveries') && role === 'ADMIN') {
      if (request.method() === 'POST') {
        state.retry()
        return route.fulfill({ status: 204 })
      }
      const status = url.searchParams.get('status')
      return route.fulfill({
        json:
          status === 'RETRYABLE'
            ? [{ id: firstId, status, attempts: 1 }]
            : status
              ? [{ id: `${secondId}-${status}`, status, attempts: 2 }]
              : [],
      })
    }
    const cursor = url.searchParams.get('cursor')
    const items = cursor ? [] : state.notifications
    return route.fulfill({ json: { items, nextCursor: null } })
  })
  return state
}

test('doctor can use the personal notification center without delivery administration', async ({ page }) => {
  await mockSession(page)
  const state = await routeNotificationApi(page, 'DOCTOR')
  await page.goto('/notificaciones')

  await expect(page.getByRole('heading', { name: /Notificaciones/ })).toContainText('2 sin leer')
  await expect(page.getByText('Recordatorio de cita', { exact: true })).toBeVisible()
  await expect(page.getByText('Nueva asignación', { exact: true })).toBeVisible()
  await expect(page.getByRole('heading', { name: 'Supervisión de entregas' })).toHaveCount(0)

  await page.getByText('Recordatorio de cita', { exact: true }).locator('..').getByRole('button', { name: 'Marcar leída' }).click()
  await expect.poll(() => state.getState().readIds).toContain(firstId)
  await page.getByRole('button', { name: 'Marcar todas como leídas' }).click()
  await expect.poll(() => state.getState().markAll).toBe(true)
})

test('admin sees delivery states and can retry only retryable entries', async ({ page }) => {
  await mockSession(page, 'ADMIN')
  const state = await routeNotificationApi(page, 'ADMIN')
  await page.goto('/notificaciones')
  await page.getByRole('button', { name: 'Actualizar' }).click()

  await expect(page.getByRole('heading', { name: 'Supervisión de entregas' })).toBeVisible()
  await expect(page.getByText('RETRYABLE · 1 intentos', { exact: true })).toBeVisible()
  await page.getByRole('button', { name: 'Reintentar' }).click()
  await expect.poll(() => state.getState().retryCount).toBe(1)
  await expect(page.getByText('Revisión manual')).toHaveCount(3)
})
