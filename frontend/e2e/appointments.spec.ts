import { readFileSync } from 'node:fs'
import { expect, test, type Page } from '@playwright/test'

const appointmentId = '00000000-0000-4000-8000-000000000052'
const patientId = '00000000-0000-4000-8000-000000000053'
const doctorId = '00000000-0000-4000-8000-000000000054'
const userId = '00000000-0000-4000-8000-000000000055'
const assignmentId = '00000000-0000-4000-8000-000000000056'
const futureDate = '2035-01-01'
const api = '/api/v1/appointments'
const fixtureLocation = process.env.KAN52_E2E_FIXTURE
const fixture:
  | { username: string; password: string; patientName: string; date: string; slot: string }
  | undefined = fixtureLocation ? JSON.parse(readFileSync(fixtureLocation, 'utf8')) : undefined

test.use({ trace: 'off', screenshot: 'off', video: 'off' })

function hour(time: string) {
  return futureDate + 'T' + time + ':00-05:00'
}

async function mockSession(page: Page, role = 'ASSISTANT') {
  const claims = Buffer.from(
    JSON.stringify({
      sub: userId,
      sid: 'synthetic-session',
      token_use: 'access',
      roles: [role],
      permissions: ['PATIENT_APPOINTMENT_CONTEXT', 'APPOINTMENT_DOCTOR_VERIFY', 'DOCTOR_LIST'],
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
  await page.route('**/api/v1/users/doctors?**', (route) =>
    route.fulfill({
      json: {
        content: [{ id: doctorId, firstName: 'Synthetic', lastName: 'Doctor' }],
        page: 0,
        size: 100,
        totalElements: 1,
      },
    }),
  )
}

test('booking displays the backend slots, handles conflict and shows cancellation history', async ({
  page,
}) => {
  await mockSession(page)
  let submissions = 0
  let state = 'SCHEDULED'
  let version = 0
  const patient = { patientId, firstName: 'Synthetic', lastName: 'Patient', doctorId }
  const view = () => ({
    id: appointmentId,
    patientId,
    doctorId,
    assignmentId,
    status: state,
    version,
    startAt: hour('08:45'),
    endAt: hour('09:30'),
    ...(state === 'CANCELLED' && { reasonCode: 'PATIENT_REQUEST' }),
  })
  await page.route(
    (url) => url.pathname === api || url.pathname.startsWith(api + '/'),
    async (route) => {
      const path = new URL(route.request().url()).pathname
      const method = route.request().method()
      if (path.endsWith('/patients')) {
        return route.fulfill({
          json: { content: [patient], page: 0, size: 20, totalElements: 1, totalPages: 1 },
        })
      }
      if (path.endsWith('/availability')) {
        return route.fulfill({
          json: {
            patientId,
            doctorId,
            date: futureDate,
            timezone: 'America/Guayaquil',
            availableSlots: [
              { startAt: hour('08:00'), endAt: hour('08:45') },
              { startAt: hour('08:45'), endAt: hour('09:30') },
            ],
          },
        })
      }
      if (path === api && method === 'POST') {
        submissions += 1
        expect(route.request().headers()['idempotency-key']).toMatch(/^[0-9a-f-]{36}$/)
        expect(route.request().postDataJSON()).toEqual({
          patientId,
          startAt: hour(submissions === 1 ? '08:00' : '08:45'),
        })
        return route.fulfill(
          submissions === 1 ? { status: 409, json: {} } : { status: 201, json: view() },
        )
      }
      if (path.endsWith('/patient')) {
        return route.fulfill({ json: { patientId, firstName: 'Synthetic', lastName: 'Patient' } })
      }
      if (path.endsWith('/history')) {
        return route.fulfill({
          json: [
            {
              id: appointmentId,
              eventType: state === 'CANCELLED' ? 'CANCELLED' : 'CREATED',
              performedBy: userId,
              occurredAt: hour('07:00'),
              newValue: view(),
            },
          ],
        })
      }
      if (path.endsWith('/status') && method === 'PATCH') {
        const body = route.request().postDataJSON()
        expect(body.version).toBe(version)
        state = body.status
        version += 1
        return route.fulfill({ json: view() })
      }
      return route.fulfill({ json: view() })
    },
  )

  await page.goto('/citas/nueva')
  await page.getByLabel('Buscar paciente por nombre').fill('Synthetic')
  await page.getByRole('button', { name: 'Buscar', exact: true }).click()
  await page.getByRole('button', { name: 'Synthetic Patient', exact: true }).click()
  await expect(page.getByText('Synthetic Doctor', { exact: true })).toBeVisible()
  await page.getByLabel('Fecha de la cita').fill(futureDate)
  await page.getByRole('button', { name: '08:00–08:45', exact: true }).click()
  await page.getByRole('button', { name: 'Confirmar reserva', exact: true }).click()
  await expect(page.getByRole('alert')).toContainText('El horario o el registro cambió')
  await page.getByRole('button', { name: '08:45–09:30', exact: true }).click()
  await page.getByRole('button', { name: 'Confirmar reserva', exact: true }).click()
  await expect(page.getByRole('heading', { name: 'Detalle de cita' })).toBeVisible()
  await expect(page.getByText('Cita registrada.')).toBeVisible()
  await page.getByRole('button', { name: 'Confirmar cita', exact: true }).click()
  await expect(page.getByText('Confirmada', { exact: true }).first()).toBeVisible()
  await page.getByRole('button', { name: 'Cancelar cita', exact: true }).click()
  await page.getByRole('dialog').getByRole('button', { name: 'Confirmar cancelación' }).click()
  const history = page.getByRole('complementary', { name: 'Historial de la cita' })
  await expect(history.getByText('Cancelada', { exact: true })).toBeVisible()
  expect(await page.evaluate(() => document.documentElement.scrollWidth)).toBe(
    page.viewportSize()?.width,
  )
})

test('a nursing session cannot open the appointments workspace', async ({ page }) => {
  await mockSession(page, 'NURSE')
  await page.goto('/citas')
  await expect(page.getByRole('heading', { name: 'Acceso denegado' })).toBeVisible()
})

test('an administrator edits weekly windows and manages dated exceptions', async ({ page }) => {
  await mockSession(page, 'ADMIN')
  await page.addInitScript(() => {
    Object.defineProperty(Crypto.prototype, 'randomUUID', {
      configurable: true,
      value: undefined,
    })
  })
  const schedulePath = api + '/schedules/' + doctorId
  let windows = [{ day: 'MONDAY', startAt: '08:00', endAt: '12:00' }]
  let exception: { id: string; startAt: string; endAt: string; reasonCode: string } | undefined
  await page.route(
    (url) => url.pathname.startsWith(schedulePath),
    async (route) => {
      const method = route.request().method()
      const path = new URL(route.request().url()).pathname
      if (method === 'GET')
        return route.fulfill({
          json: {
            doctorId,
            timezone: 'America/Guayaquil',
            windows,
            exceptions: exception ? [exception] : [],
          },
        })
      if (method === 'PUT' && path === schedulePath) {
        windows = route.request().postDataJSON().windows
        return route.fulfill({ json: windows })
      }
      if (method === 'DELETE') {
        exception = undefined
        return route.fulfill({ status: 204 })
      }
      const data = route.request().postDataJSON()
      exception = {
        id: appointmentId,
        startAt: data.date + 'T00:00:00-05:00',
        endAt: '2035-01-02T00:00:00-05:00',
        reasonCode: data.reasonCode,
      }
      return route.fulfill({ status: method === 'POST' ? 201 : 200, json: exception })
    },
  )
  const origin = process.env.FRONTEND_TEST_ORIGIN ?? 'http://127.0.0.1:4173'
  const saveWeeklyWindows = async () => {
    const requestPromise = page.waitForRequest(
      (request) => request.url().endsWith(schedulePath) && request.method() === 'PUT',
    )
    const responsePromise = page.waitForResponse(
      (response) => response.url().endsWith(schedulePath) && response.request().method() === 'PUT',
    )
    await page.getByRole('button', { name: 'Guardar horario' }).click()
    const [request, response] = await Promise.all([requestPromise, responsePromise])
    expect(response.ok()).toBe(true)
    return request.postDataJSON().windows as { startAt: string }[]
  }
  await page.goto(origin + '/citas/agendas')
  await page.getByRole('combobox', { name: 'Médico', exact: true }).selectOption(doctorId)
  await page.getByRole('button', { name: 'Añadir intervalo' }).click()
  await page.getByLabel('Inicio', { exact: true }).last().fill('14:00')
  await page.getByLabel('Fin', { exact: true }).last().fill('17:00')
  await page.getByLabel('Fin', { exact: true }).last().press('Tab')
  expect((await saveWeeklyWindows()).at(-1)?.startAt).toBe('14:00')
  await expect(page.getByLabel('Inicio', { exact: true }).last()).toHaveValue('14:00')
  await page.getByLabel('Inicio', { exact: true }).last().fill('15:00')
  await page.getByLabel('Fin', { exact: true }).last().fill('18:00')
  await page.getByLabel('Fin', { exact: true }).last().press('Tab')
  expect((await saveWeeklyWindows()).at(-1)?.startAt).toBe('15:00')
  await expect(page.getByLabel('Inicio', { exact: true }).last()).toHaveValue('15:00')
  await page.getByRole('button', { name: 'Quitar' }).last().click()
  expect((await saveWeeklyWindows()).at(-1)?.startAt).toBe('08:00')
  await expect(page.getByLabel('Inicio', { exact: true })).toHaveCount(1)
  await page.getByLabel('Fecha de excepción').fill(futureDate)
  await page.getByRole('combobox', { name: 'Tipo', exact: true }).selectOption('VACATION')
  await page.getByRole('button', { name: 'Guardar excepción' }).click()
  await expect(page.getByText('Vacaciones', { exact: true }).first()).toBeVisible()
  await page.getByRole('button', { name: 'Editar', exact: true }).click()
  await page.getByRole('combobox', { name: 'Tipo', exact: true }).selectOption('ABSENCE')
  await page.getByRole('button', { name: 'Guardar excepción' }).click()
  await page.getByRole('button', { name: 'Eliminar bloqueo', exact: true }).click()
  await expect(page.getByRole('button', { name: 'Eliminar bloqueo', exact: true })).toHaveCount(0)
})

test('books and cancels through the real services', async ({ page }) => {
  test.skip(!fixture, 'Requires a disposable KAN-52 backend fixture')
  const credentials = fixture!
  await page.goto('/citas/nueva')
  await page.getByLabel('Nombre de usuario', { exact: true }).fill(credentials.username)
  try {
    await page.getByLabel('Contraseña', { exact: true }).evaluate((element, password) => {
      Object.getOwnPropertyDescriptor(HTMLInputElement.prototype, 'value')?.set?.call(
        element,
        password,
      )
      element.dispatchEvent(new Event('input', { bubbles: true }))
    }, credentials.password)
  } catch {
    throw new Error('Could not enter the disposable login credential')
  }
  await page.getByRole('button', { name: 'Iniciar sesión', exact: true }).click()
  await expect(page.getByRole('heading', { name: 'Registrar cita' })).toBeVisible()
  await page.getByLabel('Buscar paciente por nombre').fill(credentials.patientName)
  await page.getByRole('button', { name: 'Buscar', exact: true }).click()
  await page.getByRole('button', { name: credentials.patientName, exact: true }).click()
  await page.getByLabel('Fecha de la cita').fill(credentials.date)
  await page.getByRole('button', { name: credentials.slot, exact: true }).click()
  await page.getByRole('button', { name: 'Confirmar reserva', exact: true }).click()
  await expect(page.getByRole('heading', { name: 'Detalle de cita' })).toBeVisible()
  await expect(page.getByText('Cita registrada.')).toBeVisible()
  await page.getByRole('button', { name: 'Cancelar cita', exact: true }).click()
  await page.getByRole('dialog').getByRole('button', { name: 'Confirmar cancelación' }).click()
  await expect(
    page
      .getByRole('complementary', { name: 'Historial de la cita' })
      .getByText('Cancelada', { exact: true }),
  ).toBeVisible()
})
