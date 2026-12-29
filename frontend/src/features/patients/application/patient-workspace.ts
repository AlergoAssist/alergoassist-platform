import { useQuery, useQueryClient } from '@tanstack/react-query'
import { IdentityError } from '../../auth/data-access/identity-api'
import { useSession } from '../../auth/application/session-context'
import { PatientRequestError, patientsApi } from '../data-access/patients-api'

export function patientAccess(roles: readonly string[], permissions: readonly string[]) {
  const assistant = roles.includes('ASSISTANT')
  const has = (permission: string) => permissions.includes(permission)
  const administrative = assistant && has('PATIENT_READ')
  return {
    administrative,
    create: administrative && has('PATIENT_CREATE'),
    update: administrative && has('PATIENT_UPDATE'),
    doctors: has('DOCTOR_LIST'),
    assign: administrative && has('PATIENT_ASSIGN') && has('DOCTOR_VERIFY') && has('DOCTOR_LIST'),
  }
}

export const patientKeys = {
  lists: ['patients', 'list'] as const,
  detail: (id: string) => ['patients', 'detail', id] as const,
  history: (id: string) => ['patients', 'history', id] as const,
}

export function usePatientWorkspace() {
  const { request, state } = useSession()
  const actor = state.status === 'authenticated' ? state : null
  return {
    api: patientsApi(request),
    access: patientAccess(actor?.roles ?? [], actor?.permissions ?? []),
  }
}

export function useDoctorPage(page: number, enabled: boolean) {
  const { api, access } = usePatientWorkspace()
  return useQuery({
    queryKey: ['patients', 'doctors', page],
    queryFn: ({ signal }) => api.doctors(page, 20, signal),
    enabled: enabled && access.doctors,
  })
}

export function useRefreshPatient() {
  const cache = useQueryClient()
  return (id: string) =>
    Promise.all([
      cache.invalidateQueries({ queryKey: patientKeys.detail(id) }),
      cache.invalidateQueries({ queryKey: patientKeys.history(id) }),
      cache.invalidateQueries({ queryKey: patientKeys.lists }),
    ])
}

export function patientError(
  error: unknown,
  source: 'patients' | 'assignment' | 'doctors' = 'patients',
) {
  const status = error instanceof PatientRequestError ? error.status : 0
  const problem = error instanceof PatientRequestError ? error.problem : undefined
  if (status === 401 || (error instanceof IdentityError && error.issue === 'unauthorized'))
    return 'La sesión cambió. Si sigues conectado, vuelve a intentar la operación.'
  if (status === 403) return 'Tu cuenta no tiene permiso para realizar esta operación.'
  if (status === 404) return 'El paciente no está disponible para tu cuenta.'
  if (status === 409) {
    if (problem === 'duplicate') return 'Ya existe un paciente con este tipo y número de documento.'
    if (problem === 'inactive') return 'El paciente debe estar activo para asignar un médico.'
    return 'El registro cambió. Actualiza los datos y revisa el cambio antes de volver a guardar.'
  }
  if (status === 422 && source === 'assignment')
    return 'El médico seleccionado ya no está habilitado para esta asignación. Actualiza la lista y elige otro.'
  if (status === 400) {
    if (problem === 'reason') return 'Ingresa un motivo para la reasignación.'
    return 'Revisa los datos ingresados. El servicio rechazó la solicitud.'
  }
  if (source === 'doctors') return 'No se pudo consultar la lista de médicos. Vuelve a intentarlo.'
  if (source === 'assignment' && (problem === 'identity' || status === 502 || status === 503))
    return 'No se pudo verificar o guardar la asignación. Consulta el estado actual antes de volver a intentar.'
  return 'No se pudo completar la solicitud de pacientes. Vuelve a intentarlo.'
}

export function requiresPatientRefresh(error: unknown) {
  return (
    error instanceof PatientRequestError && error.status === 409 && error.problem !== 'duplicate'
  )
}
