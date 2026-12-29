import { randomBytes, randomUUID } from 'node:crypto'
import { readFileSync } from 'node:fs'
import { expect, test, type Locator, type Page } from '@playwright/test'

const fixturePath = process.env.KAN41_E2E_ACCOUNTS_FILE
const fixture: { password: string; identity: string; patient: string } | undefined = fixturePath
  ? JSON.parse(readFileSync(fixturePath, 'utf8'))
  : undefined
const preview = process.env.FRONTEND_TEST_PREVIEW === '1'
const assetPath = (url: string) => new URL(url).pathname
const patientChunk = /^\/assets\/patient-pages-.*\.js$/
const userChunk = /^\/assets\/user-pages-.*\.js$/

test.use({ trace: 'off', screenshot: 'off', video: 'off' })

async function fillPassword(field: Locator, password: string) {
  try {
    await field.evaluate((input, value) => {
      Object.getOwnPropertyDescriptor(HTMLInputElement.prototype, 'value')?.set?.call(input, value)
      input.dispatchEvent(new Event('input', { bubbles: true }))
    }, password)
  } catch {
    throw new Error('Could not enter the disposable fixture credential')
  }
}

async function signIn(page: Page, username: string, password = fixture!.password) {
  await expect(page.getByRole('heading', { name: 'Iniciar sesión' })).toBeVisible()
  await page.getByLabel('Nombre de usuario', { exact: true }).fill(username)
  await fillPassword(page.getByLabel('Contraseña', { exact: true }), password)
  await page.getByRole('button', { name: 'Iniciar sesión', exact: true }).click()
}

async function signOut(page: Page) {
  const [response] = await Promise.all([
    page.waitForResponse((response) => assetPath(response.url()) === '/api/v1/auth/logout'),
    page.getByRole('button', { name: 'Cerrar sesión' }).click(),
  ])
  expect(response.status()).toBe(204)
  await expect(page).toHaveURL(/\/iniciar-sesion$/)
}

async function openWorkspaceLink(page: Page, name: string, mobile: boolean) {
  if (mobile) await page.getByRole('button', { name: 'Abrir menú' }).click()
  await page
    .getByRole('navigation', { name: 'Navegación principal' })
    .getByRole('link', { name, exact: true })
    .click()
  if (mobile) await expect(page.getByRole('dialog', { name: 'Menú principal' })).toHaveCount(0)
}

async function createUser(page: Page, username: string, name: string, role: string) {
  await page.getByRole('button', { name: 'Crear usuario' }).click()
  const dialog = page.getByRole('dialog', { name: 'Crear usuario' })
  await dialog.getByLabel('Nombre', { exact: true }).fill('Integration')
  await dialog.getByLabel('Apellido', { exact: true }).fill(name)
  await dialog.getByLabel('Nombre de usuario', { exact: true }).fill(username)
  await dialog.getByLabel('Correo electrónico', { exact: true }).fill(username + '@example.invalid')
  await fillPassword(dialog.getByLabel('Contraseña inicial'), fixture!.password)
  await dialog.getByRole('checkbox', { name: role }).check()
  await dialog.getByRole('checkbox', { name: /Confirmo la creación/ }).check()
  const [response] = await Promise.all([
    page.waitForResponse(
      (response) =>
        assetPath(response.url()) === '/api/v1/users' && response.request().method() === 'POST',
    ),
    dialog.getByRole('button', { name: 'Confirmar creación' }).click(),
  ])
  expect(response.status()).toBe(201)
  await expect(dialog).toHaveCount(0)
}

async function createPatient(page: Page, document: string, name: string) {
  await page.getByRole('button', { name: 'Registrar paciente', exact: true }).click()
  const dialog = page.getByRole('dialog', { name: 'Registrar paciente' })
  await dialog.getByLabel('Tipo de documento').selectOption('PASSPORT')
  await dialog.getByLabel('Número de documento').fill(document)
  await dialog.getByLabel('Nombre', { exact: true }).fill(name)
  await dialog.getByLabel('Apellido', { exact: true }).fill('Fixture')
  await dialog.getByLabel('Fecha de nacimiento').fill('1985-08-12')
  await dialog.getByLabel('Dirección').fill('Fictional integration address')
  const [response] = await Promise.all([
    page.waitForResponse(
      (response) =>
        assetPath(response.url()) === '/api/v1/patients' && response.request().method() === 'POST',
    ),
    dialog.getByRole('button', { name: 'Registrar paciente' }).click(),
  ])
  expect(response.status()).toBe(201)
  const { id } = await response.json()
  await expect(page.getByRole('link', { name: 'Abrir ficha' })).toBeVisible()
  return '/pacientes/' + id
}

test.describe('integrated clinical workspace', () => {
  test.skip(!fixture, 'Set KAN41_E2E_ACCOUNTS_FILE to the protected disposable fixture')

  test.beforeAll(() => {
    if (
      fixture?.identity !== 'http://127.0.0.1:18096' ||
      fixture?.patient !== 'http://127.0.0.1:18097' ||
      process.env.IDENTITY_DEV_PORT !== '18096' ||
      process.env.PATIENT_DEV_PORT !== '18097'
    ) {
      throw new Error('Expected the isolated KAN-41 fixture and proxy ports')
    }
  })

  test('connects administration, patient assignment and the four role sessions', async ({
    page,
    isMobile,
  }) => {
    test.setTimeout(70_000)
    const nonce = randomUUID().slice(0, 8)
    const assistant = 'kan41-assistant-' + nonce
    const doctor = 'kan41-doctor-' + nonce
    const nurse = 'kan41-nurse-' + nonce
    const doctorName = 'Specialist ' + nonce
    const assignedName = 'Assigned ' + nonce
    const otherName = 'Unassigned ' + nonce
    const documentNumber = 'KAN41-' + nonce.toUpperCase()
    const loaded = new Set<string>()
    const unexpected: string[] = []
    let signedOutRestore = true
    let signedOutRefreshes = 0
    let expectedAbsentPatient = ''
    page.on('request', (request) => {
      if (request.resourceType() === 'script') loaded.add(assetPath(request.url()))
    })
    page.on('pageerror', () => unexpected.push('page exception'))
    page.on('console', (message) => {
      if (
        message.type() === 'error' &&
        !/^Failed to load resource: .*\b(?:401|404)\b/.test(message.text())
      )
        unexpected.push('console error')
    })
    page.on('requestfailed', (request) => {
      if (request.failure()?.errorText !== 'net::ERR_ABORTED')
        unexpected.push('failed request: ' + request.resourceType())
    })
    page.on('response', (response) => {
      const path = assetPath(response.url())
      const status = response.status()
      if (status === 401 && path === '/api/v1/auth/refresh' && signedOutRestore) {
        signedOutRefreshes++
        return
      }
      if (
        status < 400 ||
        (status === 401 && path === '/api/v1/auth/me') ||
        (status === 404 && path === expectedAbsentPatient)
      )
        return
      unexpected.push('unexpected HTTP status: ' + status)
    })

    await page.goto('/pacientes')
    await expect(page).toHaveURL(/\/iniciar-sesion$/)
    expect(signedOutRefreshes).toBe(1)
    signedOutRestore = false
    if (preview) {
      expect([...loaded].some((path) => patientChunk.test(path) || userChunk.test(path))).toBe(
        false,
      )
    }
    await signIn(page, 'kan41-admin')
    await expect(page.getByRole('heading', { name: 'Acceso denegado' })).toBeVisible()
    if (preview) expect([...loaded].some((path) => patientChunk.test(path))).toBe(false)
    await openWorkspaceLink(page, 'Usuarios', isMobile)
    await expect(page.getByRole('table', { name: 'Directorio de usuarios' })).toBeVisible()
    if (preview) expect([...loaded].some((path) => userChunk.test(path))).toBe(true)
    await createUser(page, assistant, 'Assistant ' + nonce, 'Asistencia clínica')
    await createUser(page, doctor, doctorName, 'Especialista')
    await createUser(page, nurse, 'Nurse ' + nonce, 'Enfermería')
    await signOut(page)

    await signIn(page, assistant)
    await expect(page.getByRole('heading', { name: 'Acceso denegado' })).toBeVisible()
    await openWorkspaceLink(page, 'Pacientes', isMobile)
    await expect(page.getByRole('heading', { name: 'Pacientes', exact: true })).toBeVisible()
    if (preview) expect([...loaded].some((path) => patientChunk.test(path))).toBe(true)
    const unassignedPath = await createPatient(page, documentNumber + '-OTHER', otherName)
    const assignedPath = await createPatient(page, documentNumber, assignedName)
    await page.getByRole('link', { name: 'Abrir ficha' }).click()
    await expect(page.getByText('Fictional integration address')).toBeVisible()
    await page.getByRole('button', { name: 'Asignar médico', exact: true }).click()
    const assignment = page.getByRole('dialog', { name: 'Asignar médico' })
    await assignment
      .getByLabel('Médico disponible')
      .selectOption({ label: 'Integration ' + doctorName })
    await assignment.getByRole('button', { name: 'Asignar médico' }).click()
    await expect(page.getByText('Médico asignado.')).toBeVisible()
    await expect(page.getByText('Vigente', { exact: true })).toBeVisible()
    const beforeRefresh = (await page.context().cookies()).find(
      ({ name }) => name === 'identity-refresh',
    )
    expect(beforeRefresh?.httpOnly).toBe(true)
    expect(beforeRefresh?.sameSite).toBe('Strict')
    const [refresh] = await Promise.all([
      page.waitForResponse((response) => assetPath(response.url()) === '/api/v1/auth/refresh'),
      page.reload(),
    ])
    expect(refresh.status()).toBe(200)
    await expect(page.getByRole('heading', { name: assignedName + ' Fixture' })).toBeVisible()
    const afterRefresh = (await page.context().cookies()).find(
      ({ name }) => name === 'identity-refresh',
    )
    expect(!!afterRefresh?.value && afterRefresh.value !== beforeRefresh?.value).toBe(true)
    expect(await page.evaluate(() => localStorage.length + sessionStorage.length)).toBe(0)
    await signOut(page)

    // The same tab changes principal and revisits the same patient query key.
    await signIn(page, doctor)
    await expect(page.getByRole('heading', { name: assignedName + ' Fixture' })).toBeVisible()
    await expect(page.getByText(documentNumber, { exact: true })).toBeVisible()
    await expect(page.getByText('Fictional integration address')).toHaveCount(0)
    await expect(page.getByRole('heading', { name: 'Historial de asignaciones' })).toHaveCount(0)
    expectedAbsentPatient = '/api/v1/patients/' + unassignedPath.split('/').at(-1)
    await page.goto(unassignedPath)
    await expect(page.getByText('El paciente no está disponible para tu cuenta.')).toBeVisible()
    expectedAbsentPatient = ''
    await page.getByRole('link', { name: 'Volver a pacientes' }).click()
    await page.getByRole('link', { name: assignedName + ' Fixture' }).click()
    await expect(page.getByText(documentNumber, { exact: true })).toBeVisible()
    await signOut(page)

    await signIn(page, nurse)
    await expect(page.getByRole('heading', { name: assignedName + ' Fixture' })).toBeVisible()
    await expect(page.getByText(documentNumber, { exact: true })).toHaveCount(0)
    await expect(page.getByRole('heading', { name: 'Contacto y responsable' })).toHaveCount(0)
    await expect(page.getByRole('button', { name: 'Editar datos' })).toHaveCount(0)
    await openWorkspaceLink(page, 'Mi cuenta', isMobile)
    await expect(page.getByRole('heading', { name: 'Mi cuenta' })).toBeVisible()
    await page.getByRole('button', { name: 'Cambiar contraseña' }).click()
    const passwordDialog = page.getByRole('dialog', { name: 'Cambiar mi contraseña' })
    const replacement = randomBytes(24).toString('base64url') + 'aA1!'
    await fillPassword(passwordDialog.getByLabel('Contraseña actual'), fixture!.password)
    await fillPassword(passwordDialog.getByLabel('Nueva contraseña', { exact: true }), replacement)
    await fillPassword(passwordDialog.getByLabel('Confirmar nueva contraseña'), replacement)
    const [change] = await Promise.all([
      page.waitForResponse((response) => assetPath(response.url()) === '/api/v1/users/me/password'),
      passwordDialog.getByRole('button', { name: 'Confirmar cambio' }).click(),
    ])
    expect(change.status()).toBe(204)
    await expect(page.getByText(/Los cambios en tu cuenta cerraron la sesión/)).toBeVisible()
    await signIn(page, nurse, replacement)
    await expect(page.getByRole('heading', { name: 'Mi cuenta' })).toBeVisible()
    expect(await page.evaluate(() => document.documentElement.scrollWidth)).toBe(
      page.viewportSize()?.width,
    )
    await signOut(page)
    signedOutRestore = true
    await page.goto(assignedPath)
    await expect(page).toHaveURL(/\/iniciar-sesion$/)
    expect(signedOutRefreshes).toBe(2)
    expect(unexpected).toEqual([])
  })

  test('handles a deferred module failure while keeping a working recovery action', async ({
    page,
    isMobile,
  }) => {
    test.skip(
      !preview || isMobile,
      'One desktop production-preview load failure exercises the route boundary',
    )
    let failModule: () => void = () => {}
    const release = new Promise<void>((resolve) => {
      failModule = resolve
    })
    await page.route(
      (url) => userChunk.test(url.pathname),
      async (route) => {
        await release
        await route.abort()
      },
      { times: 1 },
    )
    await page.goto('/usuarios')
    await signIn(page, 'kan41-admin')
    try {
      await expect(page.getByRole('status')).toContainText('Cargando página')
    } finally {
      failModule()
    }
    await expect(page.getByRole('alert')).toContainText('No se pudo cargar la página')
    await expect(page.getByRole('navigation', { name: 'Navegación principal' })).toBeVisible()
    await page.getByRole('button', { name: 'Recargar página' }).click()
    await expect(page.getByRole('heading', { name: 'Usuarios', exact: true })).toBeVisible()
    await signOut(page)
  })

  test('preview and development expose only the allowlisted API routes', async ({
    request,
    isMobile,
  }) => {
    test.skip(isMobile, 'The same loopback proxy serves both viewports')
    const allowed = await request.get('/api/v1/auth/me')
    expect(allowed.status()).toBe(401)
    expect(!!allowed.headers()['x-csrf-token']).toBe(true)
    expect((await request.get('/api/v1/patients')).status()).toBe(401)
    expect((await request.delete('/api/v1/patients')).status()).toBe(404)
    expect(
      (
        await request.get('/internal/v1/users/00000000-0000-4000-8000-000000000000/verification')
      ).status(),
    ).toBe(404)
    expect((await request.get('/actuator/health')).status()).toBe(404)
  })
})
