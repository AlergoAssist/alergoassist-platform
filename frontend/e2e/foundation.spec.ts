import { expect, test } from '@playwright/test'

test('standalone login stays accessible when Identity is unavailable', async ({
  page,
}, testInfo) => {
  if (process.env.KAN38_E2E_OUTAGE !== '1') {
    await page.route('**/api/v1/auth/me', (route) => route.abort('connectionrefused'))
  }
  await page.goto('/pacientes')
  await expect(page).toHaveURL(/\/iniciar-sesion$/)
  await expect(page.getByRole('heading', { name: 'Iniciar sesión', level: 1 })).toBeVisible()
  await expect(page.getByRole('alert')).toContainText('El servicio de identidad no está disponible')
  await expect(page.getByRole('navigation', { name: 'Navegación principal' })).toBeHidden()
  expect(await page.evaluate(() => document.documentElement.scrollWidth)).toBe(
    page.viewportSize()?.width,
  )
  await page.screenshot({ path: testInfo.outputPath('sign-in.png'), fullPage: true })
  await page.keyboard.press('Tab')
  await expect(page.getByLabel('Nombre de usuario')).toBeFocused()
  await page.getByRole('button', { name: 'Iniciar sesión' }).click()
  await expect(page.getByText('Escribe tu nombre de usuario.')).toBeVisible()
  await expect(page.getByText('Escribe tu contraseña.')).toBeVisible()
  await expect(page.getByLabel('Contraseña', { exact: true })).toHaveAttribute('type', 'password')
  await page.getByRole('button', { name: 'Mostrar contraseña' }).click()
  await expect(page.getByLabel('Contraseña', { exact: true })).toHaveAttribute('type', 'text')
  await page.getByRole('button', { name: 'Ocultar contraseña' }).click()
  await expect(page.getByLabel('Contraseña', { exact: true })).toHaveAttribute('type', 'password')
})
