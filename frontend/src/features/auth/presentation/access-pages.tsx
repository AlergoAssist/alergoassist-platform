import { LockKeyhole } from 'lucide-react'
import { Alert } from '@/shared/ui/alert'
import { Button } from '@/shared/ui/button'
import { Card } from '@/shared/ui/card'
import { Input } from '@/shared/ui/input'
import { ModulePreview } from '@/shared/ui/module-preview'

export function SignInPage() {
  return (
    <div className="max-w-lg space-y-5">
      <div>
        <h1 className="text-[1.875rem] font-semibold tracking-tight sm:text-4xl">Iniciar sesión</h1>
        <p className="mt-2 text-sm leading-relaxed text-muted-foreground sm:text-base">
          Usa la cuenta asignada por el centro cuando se habilite el acceso.
        </p>
      </div>
      <Alert className="bg-clinical-tint">
        <LockKeyhole aria-hidden="true" />
        <p id="access-status" className="leading-relaxed">
          El inicio de sesión todavía no está habilitado.
        </p>
      </Alert>
      <Card className="p-5 sm:p-6">
        <fieldset disabled aria-describedby="access-status" className="space-y-4">
          <legend className="sr-only">Credenciales de acceso</legend>
          <label className="block text-sm font-semibold">
            Usuario
            <Input className="mt-2" autoComplete="username" />
          </label>
          <label className="block text-sm font-semibold">
            Contraseña
            <Input className="mt-2" type="password" autoComplete="current-password" />
          </label>
          <Button type="button" className="w-full">
            Iniciar sesión
          </Button>
        </fieldset>
      </Card>
    </div>
  )
}

export function AccountPage() {
  return (
    <ModulePreview
      title="Mi cuenta"
      description="Consulta tu perfil cuando esté habilitado el inicio de sesión."
    />
  )
}
