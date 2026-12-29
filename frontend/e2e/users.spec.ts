import { readFileSync } from 'node:fs'
import { expect, test, type Locator, type Page } from '@playwright/test'

const fixturePath = process.env.KAN39_E2E_ACCOUNTS_FILE
const fixture: { password: string; origin: string } | undefined = fixturePath
  ? JSON.parse(readFileSync(fixturePath, 'utf8'))
  : undefined
const admin = 'kan39-admin'

async function enterPassword(field: Locator, value: string) {
  try {
    await field.evaluate((element, fixtureValue) => {
      Object.getOwnPropertyDescriptor(HTMLInputElement.prototype, 'value')?.set?.call(
        element,
        fixtureValue,
      )
      element.dispatchEvent(new Event('input', { bubbles: true }))
    }, value)
  } catch {
    throw new Error('Could not enter the synthetic credential')
  }
}

async function signIn(page: Page, username: string, password = fixture!.password) {
  await page.getByLabel('Nombre de usuario', { exact: true }).fill(username)
  await enterPassword(page.getByLabel('Contraseña', { exact: true }), password)
  await page.getByRole('button', { name: 'Iniciar sesión', exact: true }).click()
}

async function openAsAdmin(page: Page) {
  await page.goto('/usuarios')
  await expect(page.getByRole('button', { name: 'Iniciar sesión', exact: true })).toBeEnabled()
  await signIn(page, admin)
  await expect(page.getByRole('heading', { name: 'Usuarios', exact: true })).toBeVisible()
  await expect(page.getByRole('button', { name: 'Crear usuario' })).toBeVisible()
}

async function fillProfile(dialog: Locator, user: string, lastName: string) {
  await dialog.getByLabel('Nombre', { exact: true }).fill('Prueba')
  await dialog.getByLabel('Apellido', { exact: true }).fill(lastName)
  await dialog.getByLabel('Nombre de usuario', { exact: true }).fill(user)
  await dialog.getByLabel('Correo electrónico', { exact: true }).fill(user + '@example.invalid')
}

async function submitNewLocal(page: Page, username: string) {
  await page.getByRole('button', { name: 'Crear usuario' }).click()
  const form = page.getByRole('dialog', { name: 'Crear usuario' })
  await fillProfile(form, username, 'Administración')
  await enterPassword(form.getByLabel('Contraseña inicial'), fixture!.password)
  await form.getByRole('checkbox', { name: 'Asistencia clínica' }).check()
  await form.getByRole('checkbox', { name: /Confirmo la creación/ }).check()
  await form.getByRole('button', { name: 'Confirmar creación' }).click()
  return form
}

test.describe('real local Identity user administration', () => {
  test.skip(!fixture, 'Set KAN39_E2E_ACCOUNTS_FILE to the protected disposable fixture')
  test.beforeAll(() => {
    if (process.env.IDENTITY_DEV_PORT !== '18091' || fixture?.origin !== 'http://127.0.0.1:18091') {
      throw new Error('Expected the isolated KAN-39 Identity fixture')
    }
  })

  test('reads the real directory, pages, filters and catalogs', async ({
    page,
    isMobile,
  }, info) => {
    await openAsAdmin(page)
    const filters = page.getByRole('form', { name: 'Filtros de usuarios' })
    await expect(page.getByRole('table', { name: 'Directorio de usuarios' })).toBeVisible()
    expect(await page.evaluate(() => document.documentElement.scrollWidth)).toBe(
      page.viewportSize()?.width,
    )
    await page.screenshot({ path: info.outputPath('directory.png'), fullPage: true })
    await filters.getByLabel('Por página').selectOption('10')
    await filters.getByRole('button', { name: 'Aplicar filtros' }).click()
    await expect(page.getByRole('button', { name: 'Siguiente' })).toBeEnabled()
    await page.getByRole('button', { name: 'Siguiente' }).click()
    await expect(page.getByText(/Página 2/)).toBeVisible()
    await expect(page.getByRole('button', { name: 'Anterior' })).toBeEnabled()
    await filters.getByLabel('Buscar usuarios').fill('kan39-fixture-')
    await filters.getByLabel('Filtrar por rol').selectOption('NURSE')
    await filters.getByRole('button', { name: 'Aplicar filtros' }).click()
    await expect(page.getByText(/10 usuarios · Página 1/)).toBeVisible()
    await filters.getByLabel('Estado').selectOption('INACTIVE')
    await filters.getByRole('button', { name: 'Aplicar filtros' }).click()
    await expect(page.getByText('No hay usuarios que coincidan con los filtros.')).toBeVisible()
    await page.getByRole('button', { name: 'Roles y permisos' }).click()
    await expect(page.getByRole('list', { name: 'Permisos disponibles' })).toBeVisible()
    if (!isMobile)
      await expect(
        page.getByRole('dialog').getByText('Administración', { exact: true }),
      ).toBeVisible()
    await page.getByRole('dialog').getByRole('button', { name: 'Cerrar' }).click()
    await page.goto('/usuarios/00000000-0000-4000-8000-000000000000')
    await expect(page.getByRole('alert')).toContainText('No se encontró el usuario solicitado')
  })

  test('creates and edits a local user, rejects a duplicate, and changes roles and status', async ({
    page,
    browser,
    isMobile,
  }) => {
    test.skip(isMobile, 'Writes run once on desktop against the disposable fixture')
    await openAsAdmin(page)
    await page.getByRole('button', { name: 'Crear usuario' }).click()
    const invalid = page.getByRole('dialog', { name: 'Crear usuario' })
    await invalid.getByRole('button', { name: 'Confirmar creación' }).click()
    await expect(invalid.getByText('Escribe un correo válido.')).toBeVisible()
    await invalid.getByRole('button', { name: 'Cancelar' }).click()
    const username = 'kan39-browser-' + Date.now().toString(36)
    await submitNewLocal(page, username)
    await expect(page.getByRole('status').filter({ hasText: 'Usuario creado' })).toBeVisible()
    const duplicate = await submitNewLocal(page, username)
    await expect(duplicate.getByRole('alert')).toContainText('ya están en uso')
    await duplicate.getByRole('button', { name: 'Cancelar' }).click()

    await page.getByLabel('Buscar usuarios').fill(username)
    await page.getByRole('button', { name: 'Aplicar filtros' }).click()
    await page.getByRole('link', { name: 'Prueba Administración' }).click()
    await expect(page.getByRole('heading', { name: 'Detalle de usuario' })).toBeVisible()
    await page.getByRole('button', { name: 'Editar información' }).click()
    const profile = page.getByRole('dialog', { name: 'Editar información' })
    await profile.getByLabel('Apellido', { exact: true }).fill('Editada')
    await profile.getByRole('button', { name: 'Guardar información' }).click()
    await expect(page.getByRole('heading', { name: 'Prueba Editada' })).toBeVisible()

    const roles = page.getByRole('dialog', { name: 'Modificar roles' })
    const staff = await browser.newContext({ baseURL: 'http://127.0.0.1:4173' })
    try {
      const staffPage = await staff.newPage()
      await staffPage.goto('/mi-cuenta')
      await signIn(staffPage, username)
      await expect(staffPage.getByRole('heading', { name: 'Mi cuenta' })).toBeVisible()

      await page.getByRole('button', { name: 'Modificar roles' }).click()
      await roles.getByRole('checkbox', { name: 'Asistencia clínica' }).uncheck()
      await roles.getByRole('checkbox', { name: 'Enfermería' }).check()
      await roles.getByRole('button', { name: 'Confirmar roles' }).click()
      await expect(page.getByRole('status').filter({ hasText: 'Roles actualizados' })).toBeVisible()
      await expect(page.getByText('Enfermería', { exact: true })).toBeVisible()
      await staffPage.reload()
      await expect(staffPage).toHaveURL(/\/iniciar-sesion$/)
    } finally {
      await staff.close()
    }

    await page.getByRole('button', { name: 'Desactivar usuario' }).click()
    await page.getByRole('button', { name: 'Confirmar desactivación' }).click()
    await expect(page.getByRole('status').filter({ hasText: 'Usuario desactivado' })).toBeVisible()
    await page.getByRole('button', { name: 'Modificar roles' }).click()
    await roles.getByRole('checkbox', { name: 'Enfermería' }).uncheck()
    await roles.getByRole('button', { name: 'Confirmar roles' }).click()
    await expect(page.getByText('Sin roles', { exact: true })).toBeVisible()
    await page.getByRole('button', { name: 'Activar usuario' }).click()
    const activation = page.getByRole('dialog', { name: 'Activar usuario' })
    await activation.getByRole('button', { name: 'Confirmar activación' }).click()
    await expect(activation.getByRole('alert')).toContainText('al menos un rol')
    await activation.getByRole('button', { name: 'Cancelar' }).click()
    await page.getByRole('button', { name: 'Modificar roles' }).click()
    await roles.getByRole('checkbox', { name: 'Enfermería' }).check()
    await roles.getByRole('button', { name: 'Confirmar roles' }).click()
    await expect(roles).toBeHidden()
    await page.getByRole('button', { name: 'Activar usuario' }).click()
    await page.getByRole('button', { name: 'Confirmar activación' }).click()
    await expect(page.getByRole('status').filter({ hasText: 'Usuario activado' })).toBeVisible()
  })

  test('submits a directory link and explains local directory unavailability', async ({
    page,
    isMobile,
  }) => {
    test.skip(isMobile, 'Directory response is checked once')
    await openAsAdmin(page)
    await page.getByRole('button', { name: 'Crear usuario' }).click()
    const form = page.getByRole('dialog', { name: 'Crear usuario' })
    await form.getByLabel('Tipo de cuenta').selectOption('ACTIVE_DIRECTORY')
    await expect(form.getByLabel('Contraseña inicial')).toHaveCount(0)
    await fillProfile(form, 'kan39-directory', 'Directorio')
    await form.getByLabel('Cuenta de Active Directory').fill('kan39-directory@example.invalid')
    await form.getByRole('checkbox', { name: 'Enfermería' }).check()
    await form.getByRole('checkbox', { name: /Confirmo la creación/ }).check()
    const response = page.waitForResponse(
      (result) =>
        result.url().endsWith('/api/v1/users/active-directory') && result.status() === 503,
    )
    await form.getByRole('button', { name: 'Confirmar creación' }).click()
    await response
    await expect(form.getByRole('alert')).toContainText('Active Directory no está disponible')
  })

  test('guards user routes and changes only the active local account password', async ({
    page,
    isMobile,
  }) => {
    test.skip(isMobile, 'The fixture password is changed once')
    await page.goto('/usuarios')
    await signIn(page, 'kan39-password')
    await expect(page.getByRole('heading', { name: 'Acceso denegado' })).toBeVisible()
    await expect(
      page
        .getByRole('navigation', { name: 'Navegación principal' })
        .getByRole('link', { name: 'Usuarios' }),
    ).toBeHidden()
    await page
      .getByRole('navigation', { name: 'Navegación principal' })
      .getByRole('link', { name: 'Mi cuenta' })
      .click()
    const replacement = fixture!.password + '-replacement'
    await page.getByRole('button', { name: 'Cambiar contraseña' }).click()
    const form = page.getByRole('dialog', { name: 'Cambiar mi contraseña' })
    async function change(current: string) {
      await enterPassword(form.getByLabel('Contraseña actual', { exact: true }), current)
      await enterPassword(form.getByLabel('Nueva contraseña', { exact: true }), replacement)
      await enterPassword(
        form.getByLabel('Confirmar nueva contraseña', { exact: true }),
        replacement,
      )
      await form.getByRole('button', { name: 'Confirmar cambio' }).click()
    }
    await change(fixture!.password + '-incorrect')
    await expect(form.getByRole('alert')).toContainText('Verifica la contraseña actual')
    await change(fixture!.password)
    await expect(page.getByRole('alert')).toContainText(
      'Los cambios en tu cuenta cerraron la sesión',
    )
    expect(
      (await page.context().cookies()).some((cookie) => cookie.name === 'identity-refresh'),
    ).toBe(false)
    await signIn(page, 'kan39-password', replacement)
    await expect(page.getByRole('heading', { name: 'Mi cuenta' })).toBeVisible()
  })
})
