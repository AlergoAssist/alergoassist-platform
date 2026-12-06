import { readFileSync } from 'node:fs'
import { expect, test, type Page } from '@playwright/test'

const fixturePath = process.env.KAN38_E2E_ACCOUNTS_FILE
const credentials: { password: string } | undefined = fixturePath
  ? JSON.parse(readFileSync(fixturePath, 'utf8'))
  : undefined

async function submit(page: Page, username: string, valid = true) {
  await page.getByLabel('Nombre de usuario').fill(username)
  try {
    // Keep the credential out of action timeout logs.
    await page.getByLabel('Contraseña', { exact: true }).evaluate(
      (element, value) => {
        const setter = Object.getOwnPropertyDescriptor(HTMLInputElement.prototype, 'value')?.set
        setter?.call(element, value)
        element.dispatchEvent(new Event('input', { bubbles: true }))
      },
      valid ? credentials?.password : 'fictional-wrong-password',
    )
  } catch {
    throw new Error('Could not enter the fixture credential')
  }
  await page.getByRole('button', { name: 'Iniciar sesión', exact: true }).click()
}

async function refreshCookie(page: Page) {
  return (await page.context().cookies()).find((cookie) => cookie.name === 'identity-refresh')
}

function refreshResponse(page: Page, status: number) {
  return page.waitForResponse(
    (response) =>
      new URL(response.url()).pathname === '/api/v1/auth/refresh' &&
      response.request().method() === 'POST' &&
      response.status() === status,
  )
}

test.describe('real local Identity', () => {
  test.skip(!credentials, 'Set KAN38_E2E_ACCOUNTS_FILE to the protected fictional-account fixture')

  test('login, logout, restoration, CSRF and timed renewal use Identity', async ({
    page,
    isMobile,
  }, testInfo) => {
    test.skip(isMobile, 'The mobile project runs a focused Identity case')
    await page.clock.install()
    await page.goto('/pacientes/fixture')
    await expect(page).toHaveURL(/\/iniciar-sesion$/)
    await expect(page.getByRole('button', { name: 'Iniciar sesión', exact: true })).toBeEnabled()
    await page.screenshot({ path: testInfo.outputPath('sign-in.png'), fullPage: true })
    expect(
      (await page.context().cookies()).some(
        (cookie) =>
          cookie.name === 'identity-csrf' && cookie.httpOnly && cookie.sameSite === 'Strict',
      ),
    ).toBe(true)

    await submit(page, 'kan38-admin', false)
    await expect(page.getByRole('alert')).toContainText('no son correctos')
    await page.route(
      '**/api/v1/auth/login',
      async (route) => {
        const headers = route.request().headers()
        delete headers['x-csrf-token']
        await route.continue({ headers })
      },
      { times: 1 },
    )
    await submit(page, 'kan38-admin')
    await expect(page.getByRole('alert')).toContainText('No se pudo validar la solicitud')
    await submit(page, 'kan38-admin')
    await expect(page.getByRole('heading', { name: 'Acceso denegado' })).toBeVisible()
    await expect(page).toHaveURL(/\/pacientes\/fixture$/)
    const navigation = page.getByRole('navigation', { name: 'Navegación principal' })
    await expect(navigation.getByRole('link', { name: 'Usuarios' })).toBeVisible()
    await expect(navigation.getByRole('link', { name: 'Pacientes' })).toBeHidden()
    const refresh = await refreshCookie(page)
    expect(!!refresh && refresh.httpOnly && refresh.sameSite === 'Strict' && !refresh.secure).toBe(
      true,
    )
    expect(
      await page.evaluate(
        () =>
          !document.cookie.includes('identity-refresh') &&
          !document.cookie.includes('identity-csrf') &&
          !localStorage.length &&
          !sessionStorage.length,
      ),
    ).toBe(true)

    await navigation.getByRole('link', { name: 'Mi cuenta' }).click()
    await expect(page.getByText('kan38-admin', { exact: true })).toBeVisible()
    const reloadRefresh = refreshResponse(page, 200)
    await page.reload()
    await reloadRefresh
    await expect(page.getByRole('heading', { name: 'Mi cuenta' })).toBeVisible()
    const rotated = await refreshCookie(page)
    expect(!!rotated && refresh?.value !== rotated.value).toBe(true)

    const peer = await page.context().newPage()
    const peerRenewal = refreshResponse(peer, 200)
    const ownRenewal = refreshResponse(page, 200)
    await Promise.all([page.reload(), peer.goto('/mi-cuenta'), ownRenewal, peerRenewal])
    await expect(page.getByRole('heading', { name: 'Mi cuenta' })).toBeVisible()
    await expect(peer.getByRole('heading', { name: 'Mi cuenta' })).toBeVisible()

    // Advance only the browser clock near the real 15-minute expiry.
    const renewal = refreshResponse(page, 200)
    await page.clock.fastForward(14 * 60_000 + 32_000)
    await renewal
    await expect(page.getByRole('heading', { name: 'Mi cuenta' })).toBeVisible()
    expect(
      await page.evaluate(
        async () =>
          (
            await fetch('/api/v1/auth/refresh', {
              method: 'POST',
              credentials: 'same-origin',
              headers: { 'Content-Type': 'application/json' },
              body: '{}',
            })
          ).status,
      ),
    ).toBe(403)

    const logout = page.waitForResponse(
      (response) =>
        new URL(response.url()).pathname === '/api/v1/auth/logout' && response.status() === 204,
    )
    await page.getByRole('button', { name: 'Cerrar sesión' }).click()
    await logout
    await expect(page).toHaveURL(/\/iniciar-sesion$/)
    await expect(peer).toHaveURL(/\/iniciar-sesion$/)
    await peer.close()
    expect(!!(await refreshCookie(page))).toBe(false)
    const revoked = refreshResponse(page, 401)
    await page.goto('/mi-cuenta')
    await revoked
    await expect(page).toHaveURL(/\/iniciar-sesion$/)
  })

  for (const [role, translatedRole] of [
    ['assistant', 'Asistencia clínica'],
    ['doctor', 'Especialista'],
    ['nurse', 'Enfermería'],
  ]) {
    test(
      role + ' receives clinical navigation from effective Identity permissions',
      async ({ page, isMobile }) => {
        test.skip(isMobile, 'The permission matrix runs on desktop')
        await page.goto('/usuarios/fixture')
        await expect(
          page.getByRole('button', { name: 'Iniciar sesión', exact: true }),
        ).toBeEnabled()
        await submit(page, 'kan38-' + role)
        await expect(page.getByRole('heading', { name: 'Acceso denegado' })).toBeVisible()
        const navigation = page.getByRole('navigation', { name: 'Navegación principal' })
        await expect(navigation.getByRole('link', { name: 'Usuarios' })).toBeHidden()
        await navigation.getByRole('link', { name: 'Pacientes' }).click()
        await expect(page.getByRole('heading', { name: 'Pacientes', exact: true })).toBeVisible()
        await expect(page.getByRole('form', { name: 'Filtros de pacientes' })).toBeVisible()
        await navigation.getByRole('link', { name: 'Mi cuenta' }).click()
        await expect(page.getByText(translatedRole, { exact: true })).toBeVisible()
        await page.getByRole('button', { name: 'Cerrar sesión' }).click()
        await expect(page).toHaveURL(/\/iniciar-sesion$/)
      },
    )
  }

  test('mobile sign-in and navigation use the real service', async ({
    page,
    isMobile,
  }, testInfo) => {
    test.skip(!isMobile, 'This case covers the mobile layout')
    await page.goto('/')
    await expect(page.getByRole('button', { name: 'Iniciar sesión', exact: true })).toBeEnabled()
    await page.screenshot({ path: testInfo.outputPath('sign-in.png'), fullPage: true })
    await submit(page, 'kan38-nurse')
    const menu = page.getByRole('button', { name: 'Abrir menú' })
    await menu.focus()
    await page.keyboard.press('Enter')
    await expect(page.getByRole('dialog', { name: 'Menú principal' })).toBeVisible()
    await page.keyboard.press('Escape')
    await expect(menu).toBeFocused()
    await menu.click()
    await page
      .getByRole('navigation', { name: 'Navegación principal' })
      .getByRole('link', { name: 'Pacientes' })
      .click()
    await expect(page.getByRole('heading', { name: 'Pacientes', exact: true })).toBeVisible()
    await page.getByRole('button', { name: 'Cerrar sesión' }).click()
    await expect(page).toHaveURL(/\/iniciar-sesion$/)
  })
})
