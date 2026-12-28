import { useMutation, useQuery } from '@tanstack/react-query'
import { useState } from 'react'
import { createUuid } from '@/shared/ids/uuid'
import { Button } from '@/shared/ui/button'
import {
  clinicToday,
  localDateLabel,
  rootKey,
  shiftDate,
  timeOf,
  useAppointmentWorkspace,
} from '../application/appointment-workspace'
import {
  AppointmentRequestError,
  exceptionInput,
  exceptionReasons,
  weekdays,
  windowInput,
  type ExceptionInput,
  type ScheduleException,
  type WindowInput,
} from '../data-access/appointments-api'
import {
  AppointmentHeading,
  BackToAppointments,
  ErrorNotice,
  fieldClass,
  Field,
} from './appointment-ui'

const weekdayLabels = ['Lunes', 'Martes', 'Miércoles', 'Jueves', 'Viernes', 'Sábado', 'Domingo']
const exceptionLabels = {
  ABSENCE: 'Ausencia',
  VACATION: 'Vacaciones',
  LEAVE: 'Permiso',
  TIME_BLOCK: 'Bloqueo',
  NON_WORKING_DAY: 'Día sin atención',
}

export function AppointmentSchedulesPage() {
  const { admin, doctors } = useAppointmentWorkspace()
  const [doctor, setDoctor] = useState('')
  return (
    <section className="space-y-5">
      <AppointmentHeading title="Agendas médicas" actions={<BackToAppointments />} />
      {!admin ? (
        <p role="alert">Solo un administrador puede configurar agendas.</p>
      ) : (
        <>
          <div className="rounded-xl border bg-card p-4">
            <Field label="Médico" className="max-w-md">
              <select
                className={fieldClass}
                value={doctor}
                onChange={(event) => setDoctor(event.target.value)}
              >
                <option value="">Seleccionar médico</option>
                {doctors.data?.content.map((item) => (
                  <option key={item.id} value={item.id}>
                    {item.firstName} {item.lastName}
                  </option>
                ))}
              </select>
            </Field>
            {doctors.isError && <ErrorNotice error={doctors.error} />}
            {doctors.isPending && (
              <p className="text-sm text-muted-foreground" role="status">
                Consultando médicos…
              </p>
            )}
          </div>
          {doctor && <DoctorSchedule key={doctor} doctor={doctor} />}
        </>
      )}
    </section>
  )
}

function DoctorSchedule({ doctor }: { doctor: string }) {
  const { api, refresh } = useAppointmentWorkspace()
  const [date, setDate] = useState(clinicToday)
  const [editing, setEditing] = useState<ScheduleException>()
  const schedule = useQuery({
    queryKey: [...rootKey, 'schedule', doctor, date],
    queryFn: ({ signal }) => api.schedule(doctor, date, shiftDate(date, 30), signal),
    retry: false,
  })
  const missing = schedule.error instanceof AppointmentRequestError && schedule.error.status === 404
  const remove = useMutation({
    mutationFn: (id: string) => api.removeException(doctor, id),
    onSuccess: async () => {
      setEditing(undefined)
      await refresh()
    },
  })
  if (schedule.isPending)
    return (
      <p className="text-sm text-muted-foreground" role="status">
        Cargando agenda…
      </p>
    )
  if (schedule.isError && !missing) return <ErrorNotice error={schedule.error} />
  const windows = schedule.data?.windows ?? []
  return (
    <div className="grid gap-4 xl:grid-cols-2">
      <WeeklyWindows key={JSON.stringify(windows)} doctor={doctor} initial={windows} />
      {schedule.data && (
        <section className="space-y-4 rounded-xl border bg-card p-4 sm:p-5">
          <h2 className="font-semibold">Excepciones de agenda</h2>
          <Field label="Consultar excepciones desde">
            <input
              className={fieldClass}
              type="date"
              value={date}
              onChange={(event) => {
                if (event.target.value) {
                  setDate(event.target.value)
                  setEditing(undefined)
                }
              }}
            />
          </Field>
          {schedule.data.exceptions.length === 0 && (
            <p className="text-sm text-muted-foreground">
              No hay excepciones en los próximos 31 días de este período.
            </p>
          )}
          <ul className="divide-y">
            {schedule.data.exceptions.map((item) => (
              <li key={item.id} className="flex flex-wrap items-center justify-between gap-2 py-2">
                <span className="text-sm">
                  <strong>{exceptionLabels[item.reasonCode]}</strong>
                  <br />
                  {localDateLabel(item.startAt.slice(0, 10))} ·{' '}
                  {item.startAt.slice(0, 10) !== item.endAt.slice(0, 10)
                    ? 'Todo el día'
                    : timeOf(item.startAt) + '–' + timeOf(item.endAt)}
                </span>
                <div className="flex flex-wrap gap-1">
                  <Button variant="ghost" onClick={() => setEditing(item)}>
                    Editar
                  </Button>
                  <Button
                    variant="outline"
                    disabled={remove.isPending}
                    onClick={() => remove.mutate(item.id)}
                  >
                    Eliminar bloqueo
                  </Button>
                </div>
              </li>
            ))}
          </ul>
          {remove.isError && <ErrorNotice error={remove.error} />}
          <ExceptionEditor
            key={editing?.id ?? 'new'}
            doctor={doctor}
            current={editing}
            onDone={() => setEditing(undefined)}
          />
        </section>
      )}
    </div>
  )
}

function WeeklyWindows({ doctor, initial }: { doctor: string; initial: WindowInput[] }) {
  const { api, refresh } = useAppointmentWorkspace()
  const [windows, setWindows] = useState(() =>
    initial.map((value) => ({ ...value, key: createUuid() })),
  )
  const [invalid, setInvalid] = useState(false)
  const save = useMutation({
    mutationFn: (items: WindowInput[]) => api.windows(doctor, items),
    onSuccess: refresh,
    onError: () => {
      void refresh()
    },
  })

  function minutes(time: string) {
    return Number(time.slice(0, 2)) * 60 + Number(time.slice(3, 5))
  }
  return (
    <form
      className="space-y-3 rounded-xl border bg-card p-4 sm:p-5"
      onSubmit={(event) => {
        event.preventDefault()
        const parsed = windowInput.array().max(224).safeParse(windows)
        const valid =
          parsed.success &&
          parsed.data.every((item) => minutes(item.endAt) - minutes(item.startAt) >= 45)
        setInvalid(!valid)
        if (valid) save.mutate(parsed.data)
      }}
    >
      <div className="flex flex-wrap items-center justify-between gap-2">
        <h2 className="font-semibold">Horario semanal</h2>
        <Button
          variant="outline"
          onClick={() =>
            setWindows([
              ...windows,
              {
                key: createUuid(),
                day: 'MONDAY',
                startAt: '08:00',
                endAt: '12:00',
              },
            ])
          }
        >
          Añadir intervalo
        </Button>
      </div>
      {windows.length === 0 && (
        <p className="text-sm text-muted-foreground">
          La agenda aún no tiene intervalos definidos.
        </p>
      )}
      <div className="space-y-3">
        {windows.map((item) => (
          <div
            key={item.key}
            className="grid grid-cols-2 items-end gap-2 rounded-lg border bg-background p-3 md:grid-cols-[minmax(0,1fr)_auto_auto_auto]"
          >
            <Field label="Día">
              <select
                className={fieldClass}
                value={item.day}
                onChange={(event) => {
                  const day = weekdays.find((value) => value === event.target.value)
                  if (day)
                    setWindows(
                      windows.map((value) => (value.key === item.key ? { ...value, day } : value)),
                    )
                }}
              >
                {weekdays.map((value, index) => (
                  <option value={value} key={value}>
                    {weekdayLabels[index]}
                  </option>
                ))}
              </select>
            </Field>
            <Field label="Inicio">
              <input
                className={fieldClass}
                required
                type="time"
                value={item.startAt.slice(0, 5)}
                onChange={(event) =>
                  setWindows(
                    windows.map((value) =>
                      value.key === item.key ? { ...value, startAt: event.target.value } : value,
                    ),
                  )
                }
              />
            </Field>
            <Field label="Fin">
              <input
                className={fieldClass}
                required
                type="time"
                value={item.endAt.slice(0, 5)}
                onChange={(event) =>
                  setWindows(
                    windows.map((value) =>
                      value.key === item.key ? { ...value, endAt: event.target.value } : value,
                    ),
                  )
                }
              />
            </Field>
            <Button
              variant="ghost"
              onClick={() => setWindows(windows.filter((value) => value.key !== item.key))}
            >
              Quitar
            </Button>
          </div>
        ))}
      </div>
      {invalid && (
        <p className="text-sm text-rose-700" role="alert">
          Cada intervalo debe durar al menos 45 minutos.
        </p>
      )}
      {save.isError && <ErrorNotice error={save.error} />}
      {save.isSuccess && (
        <p className="text-sm text-primary" role="status">
          Horario guardado.
        </p>
      )}
      <Button type="submit" disabled={save.isPending}>
        Guardar horario
      </Button>
    </form>
  )
}

function ExceptionEditor({
  doctor,
  current,
  onDone,
}: {
  doctor: string
  current?: ScheduleException
  onDone: () => void
}) {
  const { api, refresh } = useAppointmentWorkspace()
  const [date, setDate] = useState(current?.startAt.slice(0, 10) ?? clinicToday())
  const [wholeDay, setWholeDay] = useState(
    !current || current.startAt.slice(0, 10) !== current.endAt.slice(0, 10),
  )
  const [start, setStart] = useState(current ? timeOf(current.startAt) : '08:00')
  const [end, setEnd] = useState(current ? timeOf(current.endAt) : '09:00')
  const [reason, setReason] = useState<ExceptionInput['reasonCode']>(
    current?.reasonCode ?? 'TIME_BLOCK',
  )
  const [invalid, setInvalid] = useState(false)
  const save = useMutation({
    mutationFn: (value: ExceptionInput) => api.saveException(doctor, value, current?.id),
    onSuccess: async () => {
      onDone()
      await refresh()
    },
    onError: () => {
      void refresh()
    },
  })
  return (
    <form
      className="space-y-3 border-t pt-4"
      onSubmit={(event) => {
        event.preventDefault()
        const parsed = exceptionInput.safeParse({
          date,
          reasonCode: reason,
          ...(!wholeDay && { startAt: start, endAt: end }),
        })
        setInvalid(!parsed.success)
        if (parsed.success) save.mutate(parsed.data)
      }}
    >
      <h3 className="text-sm font-semibold">{current ? 'Editar excepción' : 'Nueva excepción'}</h3>
      <div className="grid gap-2 sm:grid-cols-2">
        <Field label="Fecha de excepción">
          <input
            required
            className={fieldClass}
            type="date"
            value={date}
            onChange={(event) => setDate(event.target.value)}
          />
        </Field>
        <Field label="Tipo">
          <select
            className={fieldClass}
            value={reason}
            onChange={(event) => {
              const value = exceptionReasons.find((candidate) => candidate === event.target.value)
              if (value) setReason(value)
            }}
          >
            {exceptionReasons.map((value) => (
              <option key={value} value={value}>
                {exceptionLabels[value]}
              </option>
            ))}
          </select>
        </Field>
      </div>
      <label className="flex w-fit items-center gap-2 text-sm">
        <input
          type="checkbox"
          checked={wholeDay}
          onChange={(event) => setWholeDay(event.target.checked)}
        />{' '}
        Todo el día
      </label>
      {!wholeDay && (
        <div className="grid grid-cols-2 gap-2">
          <Field label="Inicio del bloqueo">
            <input
              required
              className={fieldClass}
              type="time"
              value={start}
              onChange={(event) => setStart(event.target.value)}
            />
          </Field>
          <Field label="Fin del bloqueo">
            <input
              required
              className={fieldClass}
              type="time"
              value={end}
              onChange={(event) => setEnd(event.target.value)}
            />
          </Field>
        </div>
      )}
      {invalid && (
        <p role="alert" className="text-sm text-rose-700">
          El final del bloqueo debe ser posterior al inicio.
        </p>
      )}
      {save.isError && <ErrorNotice error={save.error} />}
      {save.isSuccess && !current && (
        <p role="status" className="text-sm text-primary">
          Excepción guardada.
        </p>
      )}
      <div className="flex flex-wrap gap-2">
        <Button type="submit" disabled={save.isPending}>
          Guardar excepción
        </Button>
        {current && (
          <Button variant="outline" onClick={onDone}>
            Salir de edición
          </Button>
        )}
      </div>
    </form>
  )
}
