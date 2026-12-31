import { readFileSync } from 'node:fs'
import { Agent } from 'node:https'
import { fileURLToPath } from 'node:url'
import tailwind from '@tailwindcss/vite'
import react from '@vitejs/plugin-react'
import { createLogger, defineConfig, loadEnv, type Plugin, type PreviewServer } from 'vite'
import { proxyContexts, resolveApiRoute } from './src/shared/api/routes.ts'

const frontendRoot = fileURLToPath(new URL('.', import.meta.url))
const host = '127.0.0.1'
const upstreamTimeoutMs = 8_000
const proxyOptions = { proxyTimeout: upstreamTimeoutMs, timeout: upstreamTimeoutMs }

function loopbackTarget(name: string, value: string | undefined, defaultPort: number) {
  const port = value ?? String(defaultPort)
  if (!/^\d{1,5}$/.test(port) || Number(port) < 1 || Number(port) > 65535) {
    throw new Error(`${name} must be a local port between 1 and 65535`)
  }
  return `http://${host}:${Number(port)}`
}

function qaTunnel(env: Record<string, string>) {
  const { QA_TUNNEL_CA_FILE, QA_WEB_CERT_FILE, QA_WEB_KEY_FILE } = env
  if (!QA_TUNNEL_CA_FILE || !QA_WEB_CERT_FILE || !QA_WEB_KEY_FILE) {
    throw new Error(
      'QA tunnel mode requires the QA CA and a trusted local HTTPS certificate and key',
    )
  }

  const ca = readFileSync(QA_TUNNEL_CA_FILE)
  const proxyService = (service: 'identity' | 'patient', port: number) => ({
    ...proxyOptions,
    target: `https://${host}:${port}`,
    agent: new Agent({ ca, servername: `${service}.qa.alergoassist.internal` }),
    secure: true,
    // Spring must see the browser host and port for its same-origin check.
    changeOrigin: false,
  })

  return {
    https: { cert: readFileSync(QA_WEB_CERT_FILE), key: readFileSync(QA_WEB_KEY_FILE) },
    proxy: {
      [proxyContexts.identity]: proxyService('identity', 28481),
      [proxyContexts.patient]: proxyService('patient', 28482),
    },
  }
}

function protectApiRoutes(server: Pick<PreviewServer, 'middlewares'>) {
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
}

function publicApiOnly(): Plugin {
  return {
    name: 'alergoassist-public-api-only',
    configureServer: protectApiRoutes,
    configurePreviewServer: protectApiRoutes,
  }
}

export default defineConfig(({ mode, command }) => {
  const env = loadEnv(mode, frontendRoot, [
    'IDENTITY_DEV_PORT',
    'PATIENT_DEV_PORT',
    'APPOINTMENT_DEV_PORT',
    'CONSULTATION_GRPC_WEB_PORT',
    'NOTIFICATION_DEV_PORT',
    'QA_',
  ])
  const qa = mode === 'qa-tunnel' && command === 'serve' ? qaTunnel(env) : undefined
  const plugins = [react(), tailwind(), publicApiOnly()]
  if (mode === 'pages-preview') {
    plugins.push({
      name: 'alergoassist-pages-preview',
      transformIndexHtml: {
        order: 'pre',
        handler(html) {
          const entry = '/src/main.tsx'
          if (!html.includes(entry))
            throw new Error('The Pages preview requires the Web entry point.')
          return {
            html: html.replace(entry, '/src/pages-preview.tsx'),
            tags: [{ tag: 'meta', attrs: { name: 'alergoassist-pages-preview', content: 'true' } }],
          }
        },
      },
    })
  }
  const proxy =
    mode === 'desktop'
      ? undefined
      : (qa?.proxy ?? {
          [proxyContexts.identity]: {
            ...proxyOptions,
            target: loopbackTarget('IDENTITY_DEV_PORT', env.IDENTITY_DEV_PORT, 8081),
          },
          [proxyContexts.patient]: {
            ...proxyOptions,
            target: loopbackTarget('PATIENT_DEV_PORT', env.PATIENT_DEV_PORT, 8082),
          },
          [proxyContexts.appointment]: {
            ...proxyOptions,
            target: loopbackTarget('APPOINTMENT_DEV_PORT', env.APPOINTMENT_DEV_PORT, 8083),
          },
          [proxyContexts.consultation]: {
            ...proxyOptions,
            target: loopbackTarget('CONSULTATION_GRPC_WEB_PORT', env.CONSULTATION_GRPC_WEB_PORT, 8085),
            changeOrigin: true,
          },
          [proxyContexts.notification]: {
            ...proxyOptions,
            target: loopbackTarget('NOTIFICATION_DEV_PORT', env.NOTIFICATION_DEV_PORT, 8086),
          },
        })
  const logger = createLogger()
  const logError = logger.error
  logger.error = (message, options) => {
    // Vite normally logs the failed request URL, which can contain patient search terms.
    if (message.includes('http proxy error:')) {
      logError('Local API proxy could not reach the upstream service.', {
        timestamp: options?.timestamp,
      })
      return
    }
    logError(message, options)
  }

  return {
    customLogger: logger,
    plugins,
    optimizeDeps: { entries: ['index.html'] },
    resolve: { alias: { '@': fileURLToPath(new URL('./src', import.meta.url)) } },
    server: {
      host,
      port: 5173,
      strictPort: true,
      cors: false,
      proxy,
      https: qa?.https,
      watch: {
        ignored: ['**/android/**', '**/src-tauri/**', '**/desktop-dist/**', '**/test-results/**'],
      },
    },
    preview: { host, strictPort: true, cors: false, proxy, https: qa?.https },
  }
})
