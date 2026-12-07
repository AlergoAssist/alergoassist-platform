import { randomUUID } from 'node:crypto'
import { readFileSync } from 'node:fs'
import { expect, test, type Locator, type Page } from '@playwright/test'

const fixturePath = process.env.KAN40_E2E_ACCOUNTS_FILE
const fixture: { password: string; identity: string; patient: string } | undefined = fixturePath
  ? JSON.parse(readFileSync(fixturePath, 'utf8'))
  : undefined
const origin = 'http://127.0.0.1:4173'
const patientsPath = '/api/v1/patients'
const fixtureUuid = '00000000-0000-4000-8000-000000000000'
const runId = randomUUID().slice(0, 8)
type Actor = 'admin' | 'assistant' | 'doctor-a' | 'doctor-b' | 'nurse'
type PatientRecord = {
  id: string
  status: string
  version: number
  doctorId: string | null
  firstName: string
}
type Doctor = { id: string; firstName: string; lastName: string }
type History = {
  content: { id: string; doctorId: string; active: boolean; endReason: string | null }[]
}

function cookieHeader(response: Response) {
  return response.headers
    .getSetCookie()
    .map((cookie) => cookie.split(';')[0])
    .join('; ')
}

function fixtureFetch(
  service: 'identity' | 'patient',
  path: string,
  method: string,
  json?: unknown,
  headers?: HeadersInit,
) {
  return fetch(fixture![service] + path, {
    method,
    headers: {
      ...(service === 'identity' ? { Origin: origin } : {}),
      'Content-Type': 'application/json',
      ...headers,
    },
    body: json === undefined ? undefined : JSON.stringify(json),
    signal: AbortSignal.timeout(8000),
  })
}

async function withActor<T>(actor: Actor, operation: (request: typeof fixtureFetch) => Promise<T>) {
  const csrfResponse = await fixtureFetch('identity', '/api/v1/auth/me', 'GET')
  const csrf = csrfResponse.headers.get('X-CSRF-Token') ?? ''
  const login = await fixtureFetch(
    'identity',
    '/api/v1/auth/login',
    'POST',
    {
      username: 'kan40-' + actor,
      password: fixture!.password,
    },
    { Cookie: cookieHeader(csrfResponse), 'X-CSRF-Token': csrf },
  )
  if (login.status !== 200) throw new Error('Disposable Identity login returned ' + login.status)
  const authorization = { Authorization: 'Bearer ' + (await login.json()).accessToken }
  try {
    return await operation((service, path, method, json) =>
      fixtureFetch(service, path, method, json, authorization),
    )
  } finally {
    const logout = await fixtureFetch('identity', '/api/v1/auth/logout', 'POST', undefined, {
      ...authorization,
      Cookie: cookieHeader(login) + '; ' + cookieHeader(csrfResponse),
      'X-CSRF-Token': login.headers.get('X-CSRF-Token') ?? csrf,
    })
    expect(logout.status).toBe(204)
  }
}

const patientFixture = (documentNumber: string, firstName = 'Fictional') => ({
  documentType: 'PASSPORT',
  documentNumber: documentNumber + '-' + runId,
  firstName,
  lastName: 'Fixture',
  birthDate: '1985-08-12',
  sex: 'UNKNOWN',
  address: 'Fictional Address',
  email: 'fixture@example.invalid',
})
async function createFixture(request: typeof fixtureFetch, document: string, name?: string) {
  const response = await request('patient', patientsPath, 'POST', patientFixture(document, name))
  expect(response.status).toBe(201)
  return (await response.json()) as PatientRecord
}
async function doctorCatalog(request: typeof fixtureFetch) {
  const response = await request('identity', '/api/v1/users/doctors', 'GET')
  expect(response.status).toBe(200)
  const page = (await response.json()) as { content: Doctor[] }
  return page.content
}

async function signIn(page: Page, actor: Actor, path = '/pacientes') {
  await page.goto(path)
  await expect(page.getByRole('button', { name: 'Iniciar sesión', exact: true })).toBeEnabled()
  await page.getByLabel('Nombre de usuario', { exact: true }).fill('kan40-' + actor)
  try {
    await page.getByLabel('Contraseña', { exact: true }).evaluate((field, password) => {
      Object.getOwnPropertyDescriptor(HTMLInputElement.prototype, 'value')?.set?.call(
        field,
        password,
      )
      field.dispatchEvent(new Event('input', { bubbles: true }))
    }, fixture!.password)
  } catch {
    throw new Error('Could not enter the synthetic credential')
  }
  await page.getByRole('button', { name: 'Iniciar sesión', exact: true }).click()
}

async function fillMinor(form: Locator, document: string) {
  await form.getByLabel('Número de documento').fill(document)
  await form.getByLabel('Nombre', { exact: true }).fill('Minor')
  await form.getByLabel('Apellido', { exact: true }).fill('Fixture')
  await form.getByLabel('Fecha de nacimiento').fill('2020-02-02')
}

test.describe('real Patient and Identity services', () => {
  test.skip(!fixture, 'Set KAN40_E2E_ACCOUNTS_FILE to the protected disposable fixture')

  test.beforeAll(() => {
    if (
      fixture?.identity !== 'http://127.0.0.1:18093' ||
      fixture?.patient !== 'http://127.0.0.1:18094' ||
      process.env.IDENTITY_DEV_PORT !== '18093' ||
      process.env.PATIENT_DEV_PORT !== '18094'
    ) {
      throw new Error('Expected isolated KAN-40 services and proxy ports')
    }
  })

  test('validates registration, minor guardian fields and duplicate identification', async ({
    page,
    isMobile,
  }) => {
    test.skip(
      isMobile,
      'Registration and validation run once against the shared disposable fixture',
    )
    await signIn(page, 'assistant')
    await page.getByRole('button', { name: 'Registrar paciente', exact: true }).click()
    const form = page.getByRole('dialog', { name: 'Registrar paciente' })
    await fillMinor(form, '0000000000')
    await form.getByRole('button', { name: 'Registrar paciente' }).click()
    await expect(form.getByText(/cédula ecuatoriana válida/)).toBeVisible()
    await expect(form.getByText('Ingresa el nombre del responsable del menor.')).toBeVisible()
    await expect(form.getByText('Ingresa el teléfono del responsable del menor.')).toBeVisible()
    await form.getByLabel('Tipo de documento').selectOption('PASSPORT')
    await form.getByLabel('Número de documento').fill('KAN40-MINOR-' + runId)
    await form.getByLabel('Nombre del responsable').fill('Fictional Guardian')
    await form.getByLabel('Teléfono del responsable').fill('+593 99 000 0000')
    await form.getByRole('button', { name: 'Registrar paciente' }).click()
    await expect(page.getByText('Paciente registrado.')).toBeVisible()
    await page.getByRole('link', { name: 'Abrir ficha' }).click()
    await expect(page.getByRole('heading', { name: 'Minor Fixture' })).toBeVisible()
    await expect(page.getByText('Fictional Guardian')).toBeVisible()

    await page.getByRole('link', { name: 'Volver a pacientes' }).click()
    await page.getByRole('button', { name: 'Registrar paciente', exact: true }).click()
    await fillMinor(form, 'kan40-minor-' + runId)
    await form.getByLabel('Tipo de documento').selectOption('PASSPORT')
    await form.getByLabel('Nombre del responsable').fill('Fictional Guardian')
    await form.getByLabel('Teléfono del responsable').fill('+593 99 000 0000')
    await form.getByRole('button', { name: 'Registrar paciente' }).click()
    await expect(
      form.getByText('Ya existe un paciente con este tipo y número de documento.'),
    ).toBeVisible()

    await withActor('assistant', async (request) => {
      const { status } = await request('patient', patientsPath, 'POST', {
        ...patientFixture('KAN40-NO-GUARDIAN'),
        birthDate: '2020-02-02',
      })
      expect(status).toBe(400)
      const invalidId = await request('patient', patientsPath, 'POST', {
        ...patientFixture('0000000000'),
        documentType: 'NATIONAL_ID',
        documentNumber: '0000000000',
      })
      expect(invalidId.status).toBe(400)
    })
  })

  test('edits demographics and requires review after a concurrent change', async ({
    page,
    isMobile,
  }) => {
    test.skip(isMobile, 'The same version conflict is covered on desktop')
    const patient = await withActor('assistant', (request) => createFixture(request, 'KAN40-STALE'))
    await signIn(page, 'assistant', '/pacientes/' + patient.id)
    await page.getByRole('button', { name: 'Editar datos' }).click()
    const form = page.getByRole('dialog', { name: 'Editar datos del paciente' })
    await form.getByLabel('Nombre', { exact: true }).fill('Stale')
    await withActor('assistant', async (request) => {
      const result = await request('patient', patientsPath + '/' + patient.id, 'PUT', {
        ...patientFixture('KAN40-STALE', 'Concurrent'),
        version: patient.version,
      })
      expect(result.status).toBe(200)
    })
    await form.getByRole('button', { name: 'Guardar cambios' }).click()
    await expect(form.getByText(/El registro cambió/)).toBeVisible()
    await form.getByRole('button', { name: 'Cerrar y actualizar el registro' }).click()
    await expect(page.getByRole('heading', { name: 'Concurrent Fixture' })).toBeVisible()
    await page.getByRole('button', { name: 'Editar datos' }).click()
    await form.getByLabel('Nombre', { exact: true }).fill('Reviewed')
    await form.getByRole('button', { name: 'Guardar cambios' }).click()
    await expect(page.getByText('Datos del paciente actualizados.')).toBeVisible()
    await expect(page.getByRole('heading', { name: 'Reviewed Fixture' })).toBeVisible()
  })

  test('assigns, reassigns, closes history on deactivation and reactivates', async ({
    page,
    isMobile,
  }) => {
    test.skip(isMobile, 'Lifecycle writes run once against the shared disposable fixture')
    const patientName = 'Lifecycle ' + runId
    const { patient, doctors } = await withActor('assistant', async (request) => ({
      patient: await createFixture(request, 'KAN40-ASSIGN', patientName),
      doctors: await doctorCatalog(request),
    }))
    expect(doctors.length).toBe(2)
    await signIn(page, 'assistant', '/pacientes/' + patient.id)
    await page.getByRole('button', { name: 'Asignar médico', exact: true }).click()
    const assignment = page.getByRole('dialog', { name: 'Asignar médico', exact: true })
    await assignment.getByLabel('Médico disponible').selectOption(doctors[0].id)
    await assignment.getByRole('button', { name: 'Asignar médico' }).click()
    await expect(page.getByText('Médico asignado.')).toBeVisible()

    await page.getByRole('button', { name: 'Reasignar médico', exact: true }).click()
    const reassignment = page.getByRole('dialog', { name: 'Reasignar médico', exact: true })
    await reassignment.getByLabel('Médico disponible').selectOption(doctors[1].id)
    await reassignment.getByRole('button', { name: 'Reasignar médico' }).click()
    await expect(reassignment.getByText('Este campo es obligatorio.')).toBeVisible()
    await reassignment.getByLabel('Motivo de la reasignación').fill('Fictional reassignment')
    const setDoctorStatus = (status: string) =>
      withActor('admin', async (request) => {
        const response = await request(
          'identity',
          '/api/v1/users/' + doctors[1].id + '/status',
          'PATCH',
          { status },
        )
        expect(response.status).toBe(200)
      })
    await setDoctorStatus('INACTIVE')
    try {
      await reassignment.getByRole('button', { name: 'Reasignar médico' }).click()
      await expect(reassignment.getByText(/ya no está habilitado/)).toBeVisible()
      await expect(page.getByText('Médico reasignado.')).toHaveCount(0)
      await withActor('assistant', async (request) => {
        const result = await request('patient', patientsPath + '/' + patient.id, 'GET')
        const current = (await result.json()) as PatientRecord
        expect(result.status).toBe(200)
        expect(current.doctorId === doctors[0].id && current.version === patient.version + 1).toBe(
          true,
        )
      })
    } finally {
      await setDoctorStatus('ACTIVE')
    }
    await reassignment.getByRole('button', { name: 'Cancelar' }).click()
    await page.getByRole('button', { name: 'Reasignar médico', exact: true }).click()
    await reassignment.getByLabel('Médico disponible').selectOption(doctors[1].id)
    await reassignment.getByLabel('Motivo de la reasignación').fill('Fictional reassignment')
    await reassignment.getByRole('button', { name: 'Reasignar médico' }).click()
    await expect(page.getByText('Médico reasignado.')).toBeVisible()
    await expect(page.getByText('Motivo de cierre · Fictional reassignment')).toBeVisible()
    await expect(page.getByText('Vigente', { exact: true })).toBeVisible()

    await page.getByRole('link', { name: 'Volver a pacientes' }).click()
    const filters = page.getByRole('form', { name: 'Filtros de pacientes' })
    await filters.getByLabel('Buscar por nombre').fill(patientName)
    await filters.getByLabel('Filtrar por médico').selectOption(doctors[0].id)
    await filters.getByRole('button', { name: 'Aplicar filtros' }).click()
    await expect(page.getByText(/No hay pacientes en esta página/)).toBeVisible()
    await filters.getByLabel('Filtrar por médico').selectOption(doctors[1].id)
    await filters.getByRole('button', { name: 'Aplicar filtros' }).click()
    await page.getByRole('link', { name: patientName + ' Fixture' }).click()

    await page.getByRole('button', { name: 'Desactivar paciente', exact: true }).click()
    const deactivate = page.getByRole('dialog', { name: 'Desactivar paciente' })
    await deactivate.getByLabel('Motivo del cambio').fill('Fictional closure')
    await deactivate.getByRole('button', { name: 'Desactivar paciente' }).click()
    await expect(page.getByText('Paciente desactivado.')).toBeVisible()
    await expect(page.getByText('Motivo de cierre · Fictional closure')).toBeVisible()
    await expect(page.getByRole('button', { name: 'Asignar médico', exact: true })).toHaveCount(0)

    await page.getByRole('button', { name: 'Activar paciente', exact: true }).click()
    const activate = page.getByRole('dialog', { name: 'Activar paciente' })
    await activate.getByLabel('Motivo del cambio').fill('Fictional return')
    await activate.getByRole('button', { name: 'Activar paciente' }).click()
    await expect(page.getByText('Paciente activado.')).toBeVisible()
    await expect(page.getByText('Sin asignación vigente')).toBeVisible()
    await withActor('assistant', async (request) => {
      const response = await request(
        'patient',
        patientsPath + '/' + patient.id + '/assignments',
        'GET',
      )
      const history = (await response.json()) as History
      expect(response.status).toBe(200)
      expect(history.content).toHaveLength(2)
      expect(history.content.every((entry) => !entry.active)).toBe(true)
    })
  })

  test('enforces scoped patient projections and direct-route access', async ({
    page,
    isMobile,
    browser,
  }) => {
    test.skip(isMobile, 'Role and field checks are run together on desktop')
    const { assigned, other, inactive } = await withActor('assistant', async (request) => {
      const doctors = await doctorCatalog(request)
      const doctor = doctors.find((entry) => entry.lastName === 'doctor-a')!
      const assigned = await createFixture(request, 'KAN40-ROLE-A', 'Assigned')
      const other = await createFixture(request, 'KAN40-ROLE-B', 'Unassigned')
      const inactive = await createFixture(request, 'KAN40-ROLE-C', 'Inactive')
      expect(
        (
          await request('patient', patientsPath + '/' + assigned.id + '/assignment', 'PUT', {
            doctorId: doctor.id,
            version: assigned.version,
          })
        ).status,
      ).toBe(200)
      expect(
        (
          await request('patient', patientsPath + '/' + inactive.id + '/status', 'PATCH', {
            status: 'INACTIVE',
            reason: 'Fictional role check',
            version: inactive.version,
          })
        ).status,
      ).toBe(200)
      return { assigned, other, inactive }
    })
    await signIn(page, 'admin', '/pacientes/' + assigned.id)
    await expect(page.getByRole('heading', { name: 'Acceso denegado' })).toBeVisible()
    await expect(page.getByRole('link', { name: 'Pacientes', exact: true })).toHaveCount(0)
    await withActor('admin', async (request) => {
      expect((await request('patient', patientsPath, 'GET')).status).toBe(403)
    })
    await page.getByRole('button', { name: 'Cerrar sesión' }).click()
    await expect(page).toHaveURL(/\/iniciar-sesion$/)
    await signIn(page, 'doctor-a', '/pacientes/' + assigned.id)
    await expect(page.getByRole('heading', { name: 'Assigned Fixture' })).toBeVisible()
    await expect(
      page.getByText('KAN40-ROLE-A-' + runId.toUpperCase(), { exact: true }),
    ).toBeVisible()
    await expect(page.getByText('Fictional Address', { exact: true })).toHaveCount(0)
    await expect(page.getByRole('heading', { name: 'Historial de asignaciones' })).toHaveCount(0)
    await page.goto('/pacientes/' + other.id)
    await expect(page.getByText('El paciente no está disponible para tu cuenta.')).toBeVisible()

    const nurseContext = await browser.newContext({ baseURL: origin })
    try {
      const nurse = await nurseContext.newPage()
      await signIn(nurse, 'nurse', '/pacientes/' + assigned.id)
      await expect(nurse.getByRole('heading', { name: 'Assigned Fixture' })).toBeVisible()
      await expect(
        nurse.getByText('KAN40-ROLE-A-' + runId.toUpperCase(), { exact: true }),
      ).toHaveCount(0)
      await expect(nurse.getByRole('heading', { name: 'Contacto y responsable' })).toHaveCount(0)
      await expect(nurse.getByRole('button', { name: 'Editar datos' })).toHaveCount(0)
      await nurse.goto('/pacientes/' + inactive.id)
      await expect(nurse.getByText('El paciente no está disponible para tu cuenta.')).toBeVisible()
    } finally {
      await nurseContext.close()
    }
    await withActor('nurse', async (request) => {
      expect(
        (await request('patient', patientsPath + '/' + assigned.id + '/assignments', 'GET')).status,
      ).toBe(403)
      expect((await request('identity', '/api/v1/users/doctors', 'GET')).status).toBe(403)
    })
  })

  test('supports directory paging, filters and patient dialogs on mobile', async ({
    page,
    isMobile,
  }) => {
    test.skip(!isMobile, 'Mobile workspace viewport and touch-sized controls')
    await withActor('assistant', async (request) => {
      for (let index = 0; index < 11; index++) {
        await createFixture(request, 'KAN40-PAGING-' + index, 'Paging ' + runId + ' ' + index)
      }
    })
    await signIn(page, 'assistant')
    const filters = page.getByRole('form', { name: 'Filtros de pacientes' })
    await filters.getByLabel('Buscar por nombre').fill('Paging ' + runId)
    await filters.getByLabel('Estado').selectOption('ACTIVE')
    await filters.getByLabel('Por página').selectOption('10')
    await filters.getByRole('button', { name: 'Aplicar filtros' }).click()
    const paging = page.getByRole('navigation', { name: 'Paginación de pacientes' })
    await expect(paging.getByText('Página 1 de 2')).toBeVisible()
    await paging.getByRole('button', { name: 'Siguiente' }).click()
    await expect(paging.getByText('Página 2 de 2')).toBeVisible()
    expect(await page.evaluate(() => document.documentElement.scrollWidth)).toBe(
      page.viewportSize()?.width,
    )
    await page.getByRole('table', { name: 'Directorio de pacientes' }).getByRole('link').click()
    await expect(page.getByRole('heading', { name: /Paging/ })).toBeVisible()
    await page.getByRole('button', { name: 'Editar datos' }).click()
    const dialog = page.getByRole('dialog', { name: 'Editar datos del paciente' })
    await expect(dialog).toBeVisible()
    const bounds = await dialog.boundingBox()
    expect(
      (bounds?.x ?? -1) >= 0 && (bounds?.width ?? Infinity) < (page.viewportSize()?.width ?? 0),
    ).toBe(true)
    await dialog.getByRole('button', { name: 'Cancelar' }).click()
    await expect(dialog).toHaveCount(0)
    await page.goto('/pacientes/' + fixtureUuid)
    await expect(page.getByText('El paciente no está disponible para tu cuenta.')).toBeVisible()
  })
})
