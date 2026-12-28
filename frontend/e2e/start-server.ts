import { fileURLToPath } from 'node:url'
import type { FullConfig } from '@playwright/test'
import { createServer, preview } from 'vite'

export default async function startServer(config: FullConfig) {
  const baseURL = config.projects[0].use.baseURL
  const port = baseURL ? Number(new URL(baseURL).port) : 4173
  const host = process.env.FRONTEND_TEST_HOST ?? '127.0.0.1'
  const configFile = fileURLToPath(new URL('../vite.config.ts', import.meta.url))
  if (process.env.FRONTEND_TEST_PREVIEW === '1') {
    const server = await preview({ configFile, preview: { port } })
    return () => server.close()
  }
  const server = await createServer({ configFile, server: { host, port } })

  try {
    await server.listen()
  } catch (error) {
    await server.close()
    throw error
  }

  return () => server.close()
}
