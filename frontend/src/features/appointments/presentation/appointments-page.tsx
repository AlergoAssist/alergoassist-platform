import { useQuery } from '@tanstack/react-query'
import { ChevronLeft, ChevronRight, Plus, Settings2 } from 'lucide-react'
import { useState } from 'react'
import { Link } from 'react-router'
import { paths } from '@/shared/navigation/paths'
import { Button } from '@/shared/ui/button'
import {
  clinicToday,
  localDateLabel,
  rootKey,
  shiftDate,
  statusLabels,
  timeOf,
  useAppointmentWorkspace,
  weekOf,
} from '../application/appointment-workspace'
import { appointmentStatuses, type Appointment } from '../data-access/appointments-api'
import { AppointmentHeading, ErrorNotice, fieldClass, Field, StatusBadge } from './appointment-ui'

export function AppointmentsPage() {
  const { api, admin, staff, doctors } = useAppointmentWorkspace()
  const [day, setDay] = useState(clinicToday)
  const [doctor, setDoctor] = useState('')
  const [status, setStatus] = useState('')
  const [page, setPage] = useState(0)
  const week = weekOf(day)
  const list = useQuery({
    queryKey: [...rootKey, 'list', day, doctor, status, page],
    queryFn: ({ signal }) =>
      api.list(
        {
          dateFrom: day,
          dateTo: day,
          page: String(page),
          size: '20',
          ...(doctor && { doctorId: doctor }),
          ...(status && { status }),
        },
        signal,
      ),
  })

  function select(date: string) {
    if (date) {
      setDay(date)
      setPage(0)
    }
  }

  return (
    <section className="space-y-5" aria-label="Espacio de citas">
      <AppointmentHeading
        title="Agenda de citas"
        actions={
          <>
            {admin && (
              <Button variant="outline" asChild>
                <Link to={paths.appointmentSchedules}>
                  <Settings2 /> Agendas médicas
                </Link>
              </Button>
            )}
            <Button asChild>
              <Link to={paths.appointmentBooking}>
                <Plus /> Registrar cita
              </Link>
            </Button>
          </>
        }
      />
      <div className="rounded-xl border bg-card p-4 sm:p-5">
        <div className="mb-4 flex flex-wrap items-center justify-between gap-3">
          <h2 className="text-base font-semibold">Semana del {localDateLabel(week[0])}</h2>
          <div className="flex items-center gap-2">
            <Button
              size="icon"
              variant="outline"
              aria-label="Semana anterior"
              onClick={() => select(shiftDate(day, -7))}
            >
              <ChevronLeft />
            </Button>
            <Button variant="ghost" onClick={() => select(clinicToday())}>
              Hoy
            </Button>
            <Button
              size="icon"
              variant="outline"
              aria-label="Semana siguiente"
              onClick={() => select(shiftDate(day, 7))}
            >
              <ChevronRight />
            </Button>
          </div>
        </div>
        <div className="grid grid-cols-4 gap-2 sm:grid-cols-7" aria-label="Días de la semana">
          {week.map((date) => (
            <Button
              key={date}
              variant={date === day ? 'default' : 'outline'}
              onClick={() => select(date)}
              className="min-w-0 px-1 sm:px-2"
              aria-pressed={date === day}
            >
              {localDateLabel(date)}
            </Button>
          ))}
        </div>
      </div>
      <div className="grid gap-3 rounded-xl border bg-card p-4 sm:grid-cols-3">
        <Field label="Fecha">
          <input
            className={fieldClass}
            type="date"
            value={day}
            onChange={(event) => select(event.target.value)}
          />
        </Field>
        {staff && (
          <Field label="Médico">
            <select
              className={fieldClass}
              value={doctor}
              onChange={(event) => {
                setDoctor(event.target.value)
                setPage(0)
              }}
            >
              <option value="">Todos los médicos</option>
              {doctors.data?.content.map((item) => (
                <option key={item.id} value={item.id}>
                  {item.firstName} {item.lastName}
                </option>
              ))}
            </select>
          </Field>
        )}
        <Field label="Estado">
          <select
            className={fieldClass}
            value={status}
            onChange={(event) => {
              setStatus(event.target.value)
              setPage(0)
            }}
          >
            <option value="">Todos los estados</option>
            {appointmentStatuses.map((value) => (
              <option key={value} value={value}>
                {statusLabels[value]}
              </option>
            ))}
          </select>
        </Field>
      </div>
      <div className="rounded-xl border bg-card">
        <div className="border-b px-4 py-4 sm:px-5">
          <h2 className="font-semibold">Citas del {localDateLabel(day)}</h2>
        </div>
        {list.isPending && (
          <p className="p-4 text-sm text-muted-foreground" role="status">
            Cargando citas…
          </p>
        )}
        {list.isError && (
          <div className="p-4">
            <ErrorNotice error={list.error} />
          </div>
        )}
        {list.data &&
          (list.data.content.length ? (
            <ul className="divide-y">
              {list.data.content.map((item) => (
                <AppointmentRow key={item.id} item={item} />
              ))}
            </ul>
          ) : (
            <p className="p-4 text-sm text-muted-foreground">
              No hay citas para esta fecha y filtros.
            </p>
          ))}
        {list.data && list.data.totalPages > 1 && (
          <div className="flex flex-wrap items-center justify-end gap-2 border-t p-3">
            <Button variant="outline" disabled={page === 0} onClick={() => setPage(page - 1)}>
              Anterior
            </Button>
            <span className="text-sm text-muted-foreground">
              {page + 1} de {list.data.totalPages}
            </span>
            <Button
              variant="outline"
              disabled={page + 1 >= list.data.totalPages}
              onClick={() => setPage(page + 1)}
            >
              Siguiente
            </Button>
          </div>
        )}
      </div>
    </section>
  )
}

function AppointmentRow({ item }: { item: Appointment }) {
  const { api, doctorName } = useAppointmentWorkspace()
  const patient = useQuery({
    queryKey: [...rootKey, 'name', item.patientId],
    queryFn: ({ signal }) => api.patient(item.id, signal),
  })
  const name = patient.data ? patient.data.firstName + ' ' + patient.data.lastName : item.patientId
  return (
    <li>
      <Link
        to={paths.appointments + '/' + item.id}
        className="grid min-w-0 gap-2 px-4 py-3 outline-none hover:bg-muted focus-visible:ring-2 focus-visible:ring-inset focus-visible:ring-ring sm:grid-cols-[8rem_minmax(0,1fr)_minmax(0,1fr)_auto] sm:items-center sm:px-5"
      >
        <span className="text-sm font-semibold tabular-nums">
          {timeOf(item.startAt)}–{timeOf(item.endAt)}
        </span>
        <span className="min-w-0 break-words text-sm">{name}</span>
        <span className="min-w-0 break-words text-sm text-muted-foreground">
          {doctorName(item.doctorId)}
        </span>
        <StatusBadge status={item.status} />
      </Link>
    </li>
  )
}
