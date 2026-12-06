import { ModulePreview } from '@/shared/ui/module-preview'

export function UsersPage() {
  return (
    <ModulePreview
      title="Usuarios"
      description="Directorio de cuentas del personal del centro."
      columns={['Nombre', 'Usuario', 'Rol', 'Estado']}
    />
  )
}

export function UserDetailPage() {
  return (
    <ModulePreview
      title="Detalle de usuario"
      description="Perfil y roles de la cuenta seleccionada."
    />
  )
}
