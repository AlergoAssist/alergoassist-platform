import { z } from 'zod'
import type { AuthenticatedRequest } from '../../auth/application/session'

const base = '/api/v1/appointments'
const id = z.uuid()
const count = z.int().nonnegative()
const instant = z.iso.datetime({ offset: true })
export const appointmentStatuses = [
  'SCHEDULED',
  'CONFIRMED',
  'WAITING',
  'IN_CONSULTATION',
  'COMPLETED',
  'CANCELLED',
  'NO_SHOW',
] as const
export const cancellationReasons = [
  'PATIENT_REQUEST',
  'DOCTOR_UNAVAILABLE',
  'ADMINISTRATIVE',
  'OTHER',
] as const
export const exceptionReasons = [
  'ABSENCE',
  'VACATION',
  'LEAVE',
  'TIME_BLOCK',
  'NON_WORKING_DAY',
] as const
export const weekdays = [
  'MONDAY',
  'TUESDAY',
  'WEDNESDAY',
  'THURSDAY',
  'FRIDAY',
  'SATURDAY',
  'SUNDAY',
] as const

const status = z.enum(appointmentStatuses)
const slot = z.object({ startAt: instant, endAt: instant })
const appointment = slot.extend({
  id,
  patientId: id,
  doctorId: id,
  assignmentId: id,
  status,
  version: count,
  reasonCode: z.enum(cancellationReasons).nullish(),
})
const patientName = z.object({ patientId: id, firstName: z.string(), lastName: z.string() })
const option = patientName.extend({ doctorId: id })
const availability = z.object({
  patientId: id,
  doctorId: id,
  date: z.iso.date(),
  timezone: z.string(),
  availableSlots: z.array(slot),
})
const snapshot = slot.extend({
  status,
  version: count,
  reasonCode: z.enum(cancellationReasons).nullish(),
})
const history = z.array(
  z.object({
    id,
    eventType: z.string(),
    performedBy: id,
    occurredAt: instant,
    previousValue: snapshot.nullish(),
    newValue: snapshot.nullish(),
  }),
)
export const windowInput = z.object({
  day: z.enum(weekdays),
  startAt: z.iso.time(),
  endAt: z.iso.time(),
})
const exception = slot.extend({ id, reasonCode: z.enum(exceptionReasons) })
export const exceptionInput = z
  .object({
    date: z.iso.date(),
    startAt: z.iso.time().optional(),
    endAt: z.iso.time().optional(),
    reasonCode: z.enum(exceptionReasons),
  })
  .refine(
    (value) =>
      (!value.startAt && !value.endAt) ||
      Boolean(value.startAt && value.endAt && value.startAt < value.endAt),
  )

const schedule = z.object({
  doctorId: id,
  timezone: z.string(),
  windows: z.array(windowInput),
  exceptions: z.array(exception),
})
const page = <T extends z.ZodType>(value: T) =>
  z.object({
    content: z.array(value),
    page: count,
    size: count,
    totalElements: count,
    totalPages: count,
  })

export type Appointment = z.infer<typeof appointment>
export type Status = z.infer<typeof status>
export type Slot = z.infer<typeof slot>
export type Availability = z.infer<typeof availability>
export type PatientOption = z.infer<typeof option>
export type WindowInput = z.infer<typeof windowInput>
export type ExceptionInput = z.infer<typeof exceptionInput>
export type ScheduleException = z.infer<typeof exception>
type StatusChange = {
  status: Status
  version: number
  reasonCode?: (typeof cancellationReasons)[number]
}

export class AppointmentRequestError extends Error {
  constructor(readonly status: number) {
    super('Appointment request failed')
  }
}

async function read<T>(response: Response, schema: z.ZodType<T>, expected = 200) {
  if (response.status !== expected) throw new AppointmentRequestError(response.status)
  const data = schema.safeParse(await response.json().catch(() => null))
  if (!data.success) throw new AppointmentRequestError(0)
  return data.data
}

function query(path: string, params: Record<string, string>) {
  return path + '?' + new URLSearchParams(params)
}

export function appointmentsApi(request: AuthenticatedRequest) {
  const detail = (id: string) => base + '/' + id
  const agenda = (id: string) => base + '/schedules/' + id
  return {
    list: async (params: Record<string, string>, signal?: AbortSignal) =>
      read(await request(query(base, params), { signal }), page(appointment)),
    detail: async (id: string, signal?: AbortSignal) =>
      read(await request(detail(id), { signal }), appointment),
    history: async (id: string, page: number, signal?: AbortSignal) =>
      read(
        await request(query(detail(id) + '/history', { page: String(page) }), { signal }),
        history,
      ),
    patient: async (appointmentId: string, signal?: AbortSignal) =>
      read(await request(detail(appointmentId) + '/patient', { signal }), patientName),
    search: async (search: string, pageNumber: number, signal?: AbortSignal) =>
      read(
        await request(query(base + '/patients', { search, page: String(pageNumber) }), { signal }),
        page(option),
      ),
    availability: async (patientId: string, date: string, signal?: AbortSignal) =>
      read(
        await request(query(base + '/availability', { patientId, date }), { signal }),
        availability,
      ),
    rescheduleAvailability: async (id: string, date: string, signal?: AbortSignal) =>
      read(await request(query(detail(id) + '/availability', { date }), { signal }), availability),
    book: async (patientId: string, startAt: string, idempotencyKey: string) =>
      read(
        await request(base, { method: 'POST', json: { patientId, startAt }, idempotencyKey }),
        appointment,
        201,
      ),
    reschedule: async (id: string, startAt: string, version: number) =>
      read(await request(detail(id), { method: 'PUT', json: { startAt, version } }), appointment),
    status: async (id: string, json: StatusChange) =>
      read(await request(detail(id) + '/status', { method: 'PATCH', json }), appointment),
    schedule: async (doctorId: string, dateFrom: string, dateTo: string, signal?: AbortSignal) =>
      read(await request(query(agenda(doctorId), { dateFrom, dateTo }), { signal }), schedule),
    windows: async (doctorId: string, windows: WindowInput[]) =>
      read(
        await request(agenda(doctorId), { method: 'PUT', json: { windows } }),
        z.array(windowInput),
      ),
    saveException: async (doctorId: string, value: ExceptionInput, id?: string) =>
      read(
        await request(agenda(doctorId) + '/exceptions' + (id ? '/' + id : ''), {
          method: id ? 'PUT' : 'POST',
          json: value,
        }),
        exception,
        id ? 200 : 201,
      ),
    removeException: async (doctorId: string, id: string) => {
      const response = await request(agenda(doctorId) + '/exceptions/' + id, { method: 'DELETE' })
      if (response.status !== 204) throw new AppointmentRequestError(response.status)
    },
  }
}
