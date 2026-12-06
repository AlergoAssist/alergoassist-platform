import { expect, test } from '@playwright/test'

test('home exposes the workspace at desktop and mobile widths', async ({
  page,
  isMobile,
}, testInfo) => {
  await page.goto('/')
  await expect(
    page.getByRole('heading', { name: 'Administración clínica', level: 1 }),
  ).toBeVisible()
  await expect(page.getByRole('link', { name: 'Ver módulo de usuarios' })).toBeVisible()
  await expect(page.getByRole('link', { name: 'Ver módulo de pacientes' })).toBeVisible()
  expect(await page.evaluate(() => document.documentElement.scrollWidth)).toBe(
    page.viewportSize()?.width,
  )
  await page.screenshot({ path: testInfo.outputPath('home.png'), fullPage: true })

  const menu = page.getByRole('button', { name: 'Abrir menú' })
  const navigation = page.getByRole('navigation', { name: 'Navegación principal' })
  if (isMobile) {
    await expect(navigation).toBeHidden()
    await menu.focus()
    await page.keyboard.press('Enter')
    await expect(page.getByRole('dialog', { name: 'Menú principal' })).toBeVisible()
    await page.keyboard.press('Escape')
    await expect(menu).toBeFocused()
    await menu.click()
  } else {
    await page.keyboard.press('Tab')
    await expect(page.getByRole('link', { name: 'Saltar al contenido' })).toBeFocused()
    await page.keyboard.press('Enter')
    await expect(page.getByRole('main')).toBeFocused()
  }

  await expect(navigation.getByRole('link', { name: 'Inicio' })).toHaveAttribute(
    'aria-current',
    'page',
  )
  await navigation.getByRole('link', { name: 'Pacientes' }).click()
  await expect(page.getByRole('heading', { name: 'Pacientes', exact: true })).toBeVisible()
  await expect(page.getByRole('table', { name: 'Pacientes' })).toBeVisible()
  await expect(page.getByText('El listado aún no está disponible.')).toBeVisible()
  if (isMobile) await expect(page.getByRole('dialog', { name: 'Menú principal' })).toBeHidden()
})

test('sign-in and direct routes stay inert before Identity integration', async ({ page }) => {
  const apiRequests: string[] = []
  page.on('request', (request) => {
    if (new URL(request.url()).pathname.startsWith('/api/')) apiRequests.push(request.method())
  })

  await page.goto('/iniciar-sesion')
  await expect(page.getByLabel('Usuario')).toBeDisabled()
  await expect(page.getByLabel('Contraseña')).toBeDisabled()
  await expect(page.getByRole('button', { name: 'Iniciar sesión' })).toBeDisabled()

  await page.goto('/usuarios/12345678-abcd-4321-8123-123456789abc')
  await expect(page.getByRole('heading', { name: 'Detalle de usuario' })).toBeVisible()
  await expect(page.getByText('Acceso pendiente')).toBeVisible()

  await page.goto('/ruta-desconocida')
  await expect(page.getByRole('heading', { name: 'Página no encontrada' })).toBeVisible()
  await page.getByRole('link', { name: 'Volver al inicio' }).click()
  await expect(page.getByRole('heading', { name: 'Administración clínica' })).toBeVisible()
  expect(apiRequests).toEqual([])
})
