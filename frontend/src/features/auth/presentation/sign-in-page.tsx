import { zodResolver } from '@hookform/resolvers/zod'
import {
  CircleAlert,
  Eye,
  EyeOff,
  HeartPulse,
  LoaderCircle,
  LockKeyhole,
  LogIn,
} from 'lucide-react'
import { useEffect, useState } from 'react'
import { useForm } from 'react-hook-form'
import { Navigate, useLocation } from 'react-router'
import { z } from 'zod'
import { paths } from '@/shared/navigation/paths'
import { Alert } from '@/shared/ui/alert'
import { Button } from '@/shared/ui/button'
import { Input } from '@/shared/ui/input'
import { useSession } from '../application/session-context'

const credentialsSchema = z.object({
  username: z
    .string()
    .trim()
    .min(1, 'Escribe tu nombre de usuario.')
    .max(100, 'Usa hasta 100 caracteres.'),
  password: z
    .string()
    .max(128, 'Usa hasta 128 caracteres.')
    .refine((value) => value.trim().length > 0, 'Escribe tu contraseña.'),
})

const messages = {
  unauthorized: 'El nombre de usuario o la contraseña no son correctos.',
  forbidden: 'No se pudo validar la solicitud de acceso. Vuelve a intentarlo.',
  unavailable: 'El servicio de identidad no está disponible. Inténtalo de nuevo en unos minutos.',
  'rate-limited': 'Hay demasiados intentos. Espera un momento antes de volver a intentarlo.',
  invalid: 'El servicio de identidad devolvió una respuesta inesperada. Vuelve a intentarlo.',
  storage: 'No se pudo acceder al almacenamiento seguro de la sesión en este dispositivo.',
  expired: 'Tu sesión ha caducado. Inicia sesión de nuevo.',
  'account-changed': 'Los cambios en tu cuenta cerraron la sesión. Inicia sesión de nuevo.',
  'logout-unconfirmed':
    'La sesión se cerró en este dispositivo. No se pudo confirmar el cierre en el servidor.',
}

export function SignInPage() {
  const { state, signIn, retry } = useSession()
  const location = useLocation()
  const requested: unknown = location.state?.from
  const destination =
    typeof requested === 'string' &&
    /^\/(?![/\\])/.test(requested) &&
    !requested.includes('\\') &&
    requested.split(/[?#]/, 1)[0] !== paths.signIn
      ? requested
      : paths.home
  const [visible, setVisible] = useState(false)
  const [checkingAgain, setCheckingAgain] = useState(false)
  const {
    register,
    handleSubmit,
    resetField,
    formState: { errors, isSubmitting },
  } = useForm({
    resolver: zodResolver(credentialsSchema),
    defaultValues: { username: '', password: '' },
  })

  useEffect(() => {
    document.title = 'Iniciar sesión | AlergoAssist'
  }, [])

  if (state.status === 'authenticated') return <Navigate to={destination} replace />

  const checking = state.status === 'checking' || checkingAgain
  const issue = state.status === 'checking' ? undefined : state.issue

  return (
    <main className="grid min-h-dvh grid-rows-[auto_1fr] bg-background lg:grid-cols-[minmax(20rem,0.85fr)_minmax(27rem,1.15fr)] lg:grid-rows-none">
      <section
        aria-label="AlergoAssist"
        className="access-panel relative isolate flex flex-col justify-between overflow-hidden px-6 py-6 text-sidebar-foreground sm:px-10 lg:min-h-dvh lg:px-12 lg:py-10 xl:px-16"
      >
        <div className="flex items-center gap-3">
          <span className="grid size-11 place-items-center rounded-xl bg-[#80d7be] text-petroleum">
            <HeartPulse className="size-6" aria-hidden="true" />
          </span>
          <div>
            <p className="text-lg font-semibold tracking-tight">AlergoAssist</p>
            <p className="text-xs text-sidebar-muted">Administración clínica</p>
          </div>
        </div>
        <div className="relative z-10 hidden max-w-md py-16 lg:block">
          <p className="text-4xl leading-tight font-semibold tracking-tight xl:text-5xl">
            Centro de alergología
          </p>
          <p className="mt-5 max-w-sm text-base leading-relaxed text-[#d5e9e5]">
            Portal de trabajo para el personal clínico y administrativo.
          </p>
        </div>
        <div
          aria-hidden="true"
          className="access-illustration pointer-events-none absolute right-[-7rem] bottom-[-7rem] hidden size-[28rem] place-items-center lg:grid"
        >
          <span className="absolute size-[23rem] rounded-full border border-[#9de0c8]/25" />
          <span className="absolute size-[17rem] rounded-full border border-[#9de0c8]/30" />
          <span className="absolute size-[11rem] rounded-full border border-[#9de0c8]/35" />
        </div>
        <div aria-hidden="true" className="hidden lg:block" />
      </section>
      <section className="grid content-start px-6 py-10 sm:content-center sm:px-10 lg:p-12">
        <div className="mx-auto w-full max-w-[26rem]">
          <span className="mb-5 grid size-12 place-items-center rounded-xl bg-clinical-tint text-primary">
            <LockKeyhole className="size-6" aria-hidden="true" />
          </span>
          <h1 className="text-3xl leading-tight font-semibold tracking-tight sm:text-4xl">
            Iniciar sesión
          </h1>
          <p className="mt-2 text-sm leading-relaxed text-muted-foreground sm:text-base">
            Usa el nombre de usuario y la contraseña asignados por el centro.
          </p>
          {checking && (
            <p role="status" className="mt-5 flex items-center gap-2 text-sm text-muted-foreground">
              <LoaderCircle className="size-4 motion-safe:animate-spin" aria-hidden="true" />{' '}
              Verificando la sesión…
            </p>
          )}
          {issue && !checking && (
            <Alert
              role="alert"
              className="mt-5 border-destructive/30 bg-card [&>svg]:text-destructive"
            >
              <CircleAlert aria-hidden="true" />
              <p>{messages[issue]}</p>
            </Alert>
          )}
          <form
            noValidate
            onSubmit={handleSubmit(async (credentials) => {
              try {
                await signIn(credentials)
              } finally {
                resetField('password')
                setVisible(false)
              }
            })}
            className="mt-6"
            aria-busy={checking || isSubmitting}
          >
            <fieldset disabled={checking || isSubmitting} className="space-y-5">
              <legend className="sr-only">Credenciales de acceso</legend>
              <div className="space-y-2">
                <label htmlFor="username" className="block text-sm font-semibold">
                  Nombre de usuario
                </label>
                <Input
                  id="username"
                  autoComplete="username"
                  autoCapitalize="none"
                  spellCheck={false}
                  aria-invalid={!!errors.username}
                  aria-describedby={errors.username ? 'username-error' : undefined}
                  {...register('username')}
                />
                {errors.username && (
                  <p id="username-error" role="alert" className="text-sm text-destructive">
                    {errors.username.message}
                  </p>
                )}
              </div>
              <div className="space-y-2">
                <label htmlFor="password" className="block text-sm font-semibold">
                  Contraseña
                </label>
                <div className="relative">
                  <Input
                    id="password"
                    type={visible ? 'text' : 'password'}
                    autoComplete="current-password"
                    aria-invalid={!!errors.password}
                    aria-describedby={errors.password ? 'password-error' : undefined}
                    className="pr-12"
                    {...register('password')}
                  />
                  <Button
                    variant="ghost"
                    size="icon"
                    className="absolute inset-y-0 right-0 text-muted-foreground"
                    aria-label={visible ? 'Ocultar contraseña' : 'Mostrar contraseña'}
                    aria-controls="password"
                    onClick={() => setVisible(!visible)}
                  >
                    {visible ? <EyeOff aria-hidden="true" /> : <Eye aria-hidden="true" />}
                  </Button>
                </div>
                {errors.password && (
                  <p id="password-error" role="alert" className="text-sm text-destructive">
                    {errors.password.message}
                  </p>
                )}
              </div>
              <Button type="submit" className="min-h-11 w-full" disabled={checking || isSubmitting}>
                {isSubmitting ? (
                  <LoaderCircle className="motion-safe:animate-spin" aria-hidden="true" />
                ) : (
                  <LogIn aria-hidden="true" />
                )}
                {isSubmitting ? 'Iniciando sesión…' : 'Iniciar sesión'}
              </Button>
            </fieldset>
          </form>
          {state.status === 'blocked' && (
            <Button
              variant="outline"
              className="mt-3 w-full"
              disabled={checking || isSubmitting}
              onClick={async () => {
                setCheckingAgain(true)
                try {
                  await retry()
                } finally {
                  setCheckingAgain(false)
                }
              }}
            >
              Volver a verificar la sesión
            </Button>
          )}
        </div>
      </section>
    </main>
  )
}
