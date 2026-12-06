import { fileURLToPath } from 'node:url'
import type { FullConfig } from '@playwright/test'
import { createServer } from 'vite'

export default async function startServer(config: FullConfig) {
  const baseURL = config.projects[0].use.baseURL
  const port = baseURL ? Number(new URL(baseURL).port) : 4173
  const server = await createServer({
    configFile: fileURLToPath(new URL('../vite.config.ts', import.meta.url)),
    server: { port },
  })

  try {
    await server.listen()
  } catch (error) {
    await server.close()
    throw error
  }

  return () => server.close()
}
