import { useQuery, useQueryClient } from '@tanstack/react-query'
import { useSession } from '../../auth/application/session-context'
import { patientsApi } from '../../patients/data-access/patients-api'
import {
  AppointmentRequestError,
  appointmentsApi,
  type Status,
} from '../data-access/appointments-api'

export const rootKey = ['appointments'] as const

export const statusLabels: Record<Status, string> = {
  SCHEDULED: 'Programada',
  CONFIRMED: 'Confirmada',
  WAITING: 'En espera',
  IN_CONSULTATION: 'En consulta',
  COMPLETED: 'Completada',
  CANCELLED: 'Cancelada',
  NO_SHOW: 'Inasistencia',
}

export const statusActions = {
  SCHEDULED: ['CONFIRMED', 'WAITING', 'CANCELLED'],
  CONFIRMED: ['WAITING', 'CANCELLED', 'NO_SHOW'],
  WAITING: ['IN_CONSULTATION', 'CANCELLED'],
  IN_CONSULTATION: ['COMPLETED'],
  COMPLETED: [],
  CANCELLED: [],
  NO_SHOW: [],
} satisfies Record<Status, Status[]>

export function useAppointmentWorkspace() {
  const { request, state } = useSession()
  const actor = state.status === 'authenticated' ? state : null
  const admin = actor?.roles.includes('ADMIN') === true
  const staff = admin || actor?.roles.includes('ASSISTANT') === true
  const doctors = useQuery({
    queryKey: [...rootKey, 'doctors'],
    queryFn: ({ signal }) => patientsApi(request).doctors(0, 100, signal),
    enabled: Boolean(actor?.permissions.includes('DOCTOR_LIST')),
  })
  const queryClient = useQueryClient()
  const doctorName = (id: string) => {
    const profile =
      actor?.profile.id === id
        ? actor.profile
        : doctors.data?.content.find((value) => value.id === id)
    return profile ? profile.firstName + ' ' + profile.lastName : id
  }
  return {
    api: appointmentsApi(request),
    admin,
    staff,
    doctors,
    doctorName,
    refresh: () => queryClient.invalidateQueries({ queryKey: rootKey }),
  }
}

export function appointmentMessage(error: unknown) {
  const status = error instanceof AppointmentRequestError ? error.status : 0
  if (status === 403) return 'Tu cuenta no tiene permiso para realizar esta operación.'
  if (status === 404) return 'El registro no está disponible.'
  if (status === 409)
    return 'El horario o el registro cambió. Revisa los datos actualizados antes de continuar.'
  if (status === 422) return 'El horario, el estado o la asignación ya no permite esta operación.'
  if (status === 400) return 'Revisa los datos ingresados.'
  if (status === 401) return 'La sesión cambió. Vuelve a iniciar sesión si es necesario.'
  return 'El servicio de citas no pudo completar la solicitud. Intenta de nuevo.'
}

export function clinicToday() {
  return new Intl.DateTimeFormat('sv-SE', {
    timeZone: import.meta.env.VITE_APPOINTMENT_TIMEZONE ?? 'America/Guayaquil',
  }).format(new Date())
}

export function shiftDate(date: string, days: number) {
  const value = new Date(date + 'T00:00:00Z')
  value.setUTCDate(value.getUTCDate() + days)
  return value.toISOString().slice(0, 10)
}

export function weekOf(date: string) {
  const day = new Date(date + 'T00:00:00Z').getUTCDay()
  const monday = shiftDate(date, -((day + 6) % 7))
  return Array.from({ length: 7 }, (_, index) => shiftDate(monday, index))
}

export function localDateLabel(date: string) {
  return new Intl.DateTimeFormat('es-EC', { dateStyle: 'medium', timeZone: 'UTC' }).format(
    new Date(date + 'T00:00:00Z'),
  )
}

export const timeOf = (dateTime: string) => dateTime.slice(11, 16)
