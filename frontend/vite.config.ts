import { fileURLToPath } from 'node:url'
import tailwind from '@tailwindcss/vite'
import react from '@vitejs/plugin-react'
import { defineConfig, loadEnv, type Plugin } from 'vite'
import { proxyContexts, resolveApiRoute } from './src/shared/api/routes.ts'

const frontendRoot = fileURLToPath(new URL('.', import.meta.url))
const host = '127.0.0.1'
const upstreamTimeoutMs = 8_000

function loopbackTarget(name: string, value: string | undefined, defaultPort: number) {
  const port = value ?? String(defaultPort)
  if (!/^\d{1,5}$/.test(port) || Number(port) < 1 || Number(port) > 65535) {
    throw new Error(`${name} must be a local port between 1 and 65535`)
  }
  return `http://${host}:${Number(port)}`
}

function publicApiOnly(): Plugin {
  return {
    name: 'alergoassist-public-api-only',
    configureServer(server) {
      server.middlewares.use((request, response, next) => {
        const target = request.url ?? ''
        if (!/^\/(api|internal|actuator|swagger-ui(?:\.html)?|v3)(?=[/?]|$)/.test(target)) {
          return next()
        }
        if (resolveApiRoute(request.method ?? '', target)) return next()

        response.writeHead(404, {
          'Content-Type': 'application/problem+json',
          'Cache-Control': 'no-store',
        })
        response.end(JSON.stringify({ status: 404, title: 'Not Found' }))
      })
    },
  }
}

export default defineConfig(({ mode }) => {
  const env = loadEnv(mode, frontendRoot, ['IDENTITY_DEV_PORT', 'PATIENT_DEV_PORT'])
  const proxyOptions = { proxyTimeout: upstreamTimeoutMs, timeout: upstreamTimeoutMs }

  return {
    plugins: [react(), tailwind(), publicApiOnly()],
    resolve: { alias: { '@': fileURLToPath(new URL('./src', import.meta.url)) } },
    server: {
      host,
      port: 5173,
      strictPort: true,
      cors: false,
      proxy: {
        [proxyContexts.identity]: {
          ...proxyOptions,
          target: loopbackTarget('IDENTITY_DEV_PORT', env.IDENTITY_DEV_PORT, 8081),
        },
        [proxyContexts.patient]: {
          ...proxyOptions,
          target: loopbackTarget('PATIENT_DEV_PORT', env.PATIENT_DEV_PORT, 8082),
        },
      },
    },
    preview: { host, strictPort: true, cors: false, proxy: {} },
  }
})
