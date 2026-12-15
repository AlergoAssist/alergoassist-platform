import { useMutation, useQuery } from '@tanstack/react-query'
import { useEffect, useState } from 'react'
import { Link, useLocation, useParams } from 'react-router'
import { useSession } from '@/features/auth/application/session-context'
import { paths } from '@/shared/navigation/paths'
import {
  Dialog,
  DialogContent,
  DialogDescription,
  DialogTitle,
  DialogTrigger,
} from '@/shared/ui/dialog'
import { Button } from '@/shared/ui/button'
import {
  appointmentStatuses,
  cancellationReasons,
  type Appointment,
} from '../data-access/appointments-api'
import {
  clinicToday,
  localDateLabel,
  rootKey,
  statusActions,
  statusLabels,
  timeOf,
  useAppointmentWorkspace,
} from '../application/appointment-workspace'
import {
  AppointmentHeading,
  BackToAppointments,
  ErrorNotice,
  fieldClass,
  Field,
  SlotPicker,
  StatusBadge,
} from './appointment-ui'

const actionLabels = {
  CONFIRMED: 'Confirmar cita',
  WAITING: 'Registrar llegada',
  IN_CONSULTATION: 'Iniciar consulta',
  COMPLETED: 'Finalizar consulta',
  NO_SHOW: 'Registrar inasistencia',
} as const
const reasonLabels = {
  PATIENT_REQUEST: 'Solicitud del paciente',
  DOCTOR_UNAVAILABLE: 'Médico no disponible',
  ADMINISTRATIVE: 'Motivo administrativo',
  OTHER: 'Otro motivo',
}

export function AppointmentDetailPage() {
  const { id = '' } = useParams()
  const location = useLocation()
  const { api } = useAppointmentWorkspace()
  const response = useQuery({
    queryKey: [...rootKey, 'detail', id],
    queryFn: ({ signal }) => api.detail(id, signal),
  })
  return (
    <section className="space-y-5">
      <AppointmentHeading title="Detalle de cita" actions={<BackToAppointments />} />
      {location.state?.booked && (
        <p role="status" className="rounded-lg bg-clinical-tint p-3 text-sm text-primary">
          Cita registrada.
        </p>
      )}
      {response.isPending && <p role="status">Cargando cita…</p>}
      {response.isError && <ErrorNotice error={response.error} />}
      {response.data && <AppointmentDetails appointment={response.data} />}
    </section>
  )
}

function AppointmentDetails({ appointment: item }: { appointment: Appointment }) {
  const { api, doctorName, refresh } = useAppointmentWorkspace()
  const { state } = useSession()
  const [cancelOpen, setCancelOpen] = useState(false)
  const [reason, setReason] = useState<(typeof cancellationReasons)[number]>('PATIENT_REQUEST')
  const [historyPage, setHistoryPage] = useState(0)
  const [reschedule, setReschedule] = useState(false)
  const [currentTime, setCurrentTime] = useState(Date.now)
  useEffect(() => {
    const interval = setInterval(() => setCurrentTime(Date.now()), 15_000)
    return () => clearInterval(interval)
  }, [])
  const patient = useQuery({
    queryKey: [...rootKey, 'name', item.patientId],
    queryFn: ({ signal }) => api.patient(item.id, signal),
  })
  const history = useQuery({
    queryKey: [...rootKey, 'history', item.id, historyPage],
    queryFn: ({ signal }) => api.history(item.id, historyPage, signal),
  })
  const statusMutation = useMutation({
    mutationFn: (next: Parameters<typeof api.status>[1]) => api.status(item.id, next),
    onSuccess: async () => {
      setCancelOpen(false)
      await refresh()
    },
    onError: () => {
      void refresh()
    },
  })
  const allowed = statusActions[item.status]
  const canConsult =
    state.status === 'authenticated' &&
    (state.roles.includes('ADMIN') || (state.roles.includes('DOCTOR') && state.profile.id === item.doctorId))
  const canMove =
    (item.status === 'SCHEDULED' || item.status === 'CONFIRMED') &&
    Date.parse(item.startAt) > currentTime
  const duration = (Date.parse(item.endAt) - Date.parse(item.startAt)) / 60_000

  return (
    <div className="grid gap-4 lg:grid-cols-[minmax(0,1.2fr)_minmax(0,1fr)]">
      <div className="space-y-4">
        <div className="space-y-4 rounded-xl border bg-card p-4 sm:p-5">
          <StatusBadge status={item.status} />
          <dl className="grid gap-4 sm:grid-cols-2">
            <div>
              <dt className="text-sm text-muted-foreground">Paciente</dt>
              <dd className="break-words font-medium">
                {patient.data
                  ? patient.data.firstName + ' ' + patient.data.lastName
                  : item.patientId}
              </dd>
            </div>
            <div>
              <dt className="text-sm text-muted-foreground">Médico responsable</dt>
              <dd className="break-words font-medium">{doctorName(item.doctorId)}</dd>
            </div>
            <div>
              <dt className="text-sm text-muted-foreground">Fecha</dt>
              <dd className="font-medium">{localDateLabel(item.startAt.slice(0, 10))}</dd>
            </div>
            <div>
              <dt className="text-sm text-muted-foreground">Horario</dt>
              <dd className="font-medium">
                {timeOf(item.startAt)}–{timeOf(item.endAt)} · {duration} min
              </dd>
            </div>
            {item.reasonCode && (
              <div>
                <dt className="text-sm text-muted-foreground">Motivo de cancelación</dt>
                <dd>{reasonLabels[item.reasonCode]}</dd>
              </div>
            )}
          </dl>
          <div className="flex flex-wrap gap-2">
            {canMove && (
              <Button variant="outline" onClick={() => setReschedule(!reschedule)}>
                Reprogramar cita
              </Button>
            )}
            {allowed
              .filter(
                (next) =>
                  next !== 'CANCELLED' &&
                  next !== 'IN_CONSULTATION' &&
                  next !== 'COMPLETED' &&
                  (next !== 'NO_SHOW' || Date.parse(item.endAt) <= currentTime),
              )
              .map(
                (next) =>
                  next in actionLabels && (
                    <Button
                      key={next}
                      variant="outline"
                      disabled={statusMutation.isPending}
                      onClick={() => statusMutation.mutate({ status: next, version: item.version })}
                    >
                      {actionLabels[next as keyof typeof actionLabels]}
                    </Button>
                  ),
              )}
            {canConsult && ['WAITING', 'IN_CONSULTATION', 'COMPLETED'].includes(item.status) && (
              <Button asChild>
                <Link to={paths.consultation.replace(':id', item.id)}>
                  {item.status === 'WAITING' ? 'Iniciar consulta' : item.status === 'COMPLETED' ? 'Ver consulta' : 'Continuar consulta'}
                </Link>
              </Button>
            )}
            {allowed.some((next) => next === 'CANCELLED') && (
              <Dialog open={cancelOpen} onOpenChange={setCancelOpen}>
                <DialogTrigger asChild>
                  <Button variant="outline" disabled={statusMutation.isPending}>
                    Cancelar cita
                  </Button>
                </DialogTrigger>
                <DialogContent>
                  <DialogTitle>Cancelar esta cita</DialogTitle>
                  <DialogDescription>
                    El horario quedará disponible y la cancelación se conservará en el historial.
                  </DialogDescription>
                  <Field label="Motivo de cancelación">
                    <select
                      className={fieldClass}
                      value={reason}
                      onChange={(event) => {
                        const selected = cancellationReasons.find(
                          (value) => value === event.target.value,
                        )
                        if (selected) setReason(selected)
                      }}
                    >
                      {cancellationReasons.map((value) => (
                        <option value={value} key={value}>
                          {reasonLabels[value]}
                        </option>
                      ))}
                    </select>
                  </Field>
                  {statusMutation.isError && <ErrorNotice error={statusMutation.error} />}
                  <Button
                    disabled={statusMutation.isPending}
                    onClick={() =>
                      statusMutation.mutate({
                        status: 'CANCELLED',
                        reasonCode: reason,
                        version: item.version,
                      })
                    }
                  >
                    Confirmar cancelación
                  </Button>
                </DialogContent>
              </Dialog>
            )}
          </div>
          {statusMutation.isError && !cancelOpen && <ErrorNotice error={statusMutation.error} />}
        </div>
        {reschedule && canMove && (
          <RescheduleForm
            key={item.version}
            appointment={item}
            onDone={() => setReschedule(false)}
          />
        )}
      </div>
      <aside
        className="space-y-3 rounded-xl border bg-card p-4 sm:p-5"
        aria-label="Historial de la cita"
      >
        <h2 className="font-semibold">Historial de cambios</h2>
        {history.isPending && (
          <p role="status" className="text-sm text-muted-foreground">
            Cargando historial…
          </p>
        )}
        {history.isError && <ErrorNotice error={history.error} />}
        {history.data?.length === 0 && (
          <p className="text-sm text-muted-foreground">No hay cambios registrados.</p>
        )}
        <ol className="divide-y">
          {history.data?.map((entry) => (
            <li className="py-2" key={entry.id}>
              <p className="text-sm font-medium">
                {entry.eventType === 'RESCHEDULED'
                  ? 'Reprogramada'
                  : entry.eventType === 'CREATED'
                    ? 'Registrada'
                    : appointmentStatuses.includes(entry.eventType as Appointment['status'])
                      ? statusLabels[entry.eventType as Appointment['status']]
                      : 'Cambio de cita'}
              </p>
              <p className="text-xs text-muted-foreground">
                {new Intl.DateTimeFormat('es-EC', {
                  dateStyle: 'medium',
                  timeStyle: 'short',
                  timeZone: import.meta.env.VITE_APPOINTMENT_TIMEZONE ?? 'America/Guayaquil',
                }).format(new Date(entry.occurredAt))}
              </p>
            </li>
          ))}
        </ol>
        {(historyPage > 0 || history.data?.length === 20) && (
          <div className="flex gap-2">
            <Button
              variant="outline"
              onClick={() => setHistoryPage(historyPage - 1)}
              disabled={!historyPage}
            >
              Anterior
            </Button>
            <Button
              variant="outline"
              onClick={() => setHistoryPage(historyPage + 1)}
              disabled={history.data?.length !== 20}
            >
              Siguiente
            </Button>
          </div>
        )}
      </aside>
    </div>
  )
}

function RescheduleForm({ appointment, onDone }: { appointment: Appointment; onDone: () => void }) {
  const { api, refresh } = useAppointmentWorkspace()
  const [date, setDate] = useState(appointment.startAt.slice(0, 10))
  const [start, setStart] = useState('')
  const slots = useQuery({
    queryKey: [...rootKey, 'reschedule', appointment.id, date],
    queryFn: ({ signal }) => api.rescheduleAvailability(appointment.id, date, signal),
    enabled: date !== '',
  })
  const save = useMutation({
    mutationFn: (startAt: string) => api.reschedule(appointment.id, startAt, appointment.version),
    onSuccess: async () => {
      onDone()
      await refresh()
    },
    onError: () => {
      setStart('')
      void refresh()
    },
  })
  return (
    <form
      className="space-y-3 rounded-xl border bg-card p-4 sm:p-5"
      onSubmit={(event) => {
        event.preventDefault()
        if (slots.data?.availableSlots.some((slot) => slot.startAt === start)) save.mutate(start)
      }}
    >
      <h2 className="font-semibold">Nuevo horario</h2>
      <Field label="Nueva fecha">
        <input
          className={fieldClass}
          type="date"
          min={clinicToday()}
          value={date}
          required
          onChange={(event) => {
            setDate(event.target.value)
            setStart('')
          }}
        />
      </Field>
      {date && slots.isPending && (
        <p role="status" className="text-sm text-muted-foreground">
          Consultando disponibilidad…
        </p>
      )}
      {slots.isError && <ErrorNotice error={slots.error} />}
      {slots.data && (
        <SlotPicker slots={slots.data.availableSlots} selected={start} onSelect={setStart} />
      )}
      {save.isError && <ErrorNotice error={save.error} />}
      <Button type="submit" disabled={!start || save.isPending}>
        Guardar nuevo horario
      </Button>
    </form>
  )
}
