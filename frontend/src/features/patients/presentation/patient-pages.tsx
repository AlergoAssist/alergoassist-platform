import { ModulePreview } from '@/shared/ui/module-preview'

export function PatientsPage() {
  return (
    <ModulePreview
      title="Pacientes"
      description="Directorio de pacientes del centro y sus asignaciones."
      columns={['Nombre', 'Especialista', 'Estado']}
    />
  )
}

export function PatientDetailPage() {
  return (
    <ModulePreview
      title="Detalle de paciente"
      description="Datos y asignación del paciente seleccionado según tu perfil."
    />
  )
}
