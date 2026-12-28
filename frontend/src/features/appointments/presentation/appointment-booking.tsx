import { useMutation, useQuery } from '@tanstack/react-query'
import { useRef, useState } from 'react'
import { useNavigate } from 'react-router'
import { createUuid } from '@/shared/ids/uuid'
import { paths } from '@/shared/navigation/paths'
import { Button } from '@/shared/ui/button'
import { clinicToday, rootKey, useAppointmentWorkspace } from '../application/appointment-workspace'
import { AppointmentRequestError, type PatientOption } from '../data-access/appointments-api'
import {
  AppointmentHeading,
  BackToAppointments,
  ErrorNotice,
  fieldClass,
  Field,
  SlotPicker,
} from './appointment-ui'

export function AppointmentBookingPage() {
  const { api, doctorName, refresh } = useAppointmentWorkspace()
  const navigate = useNavigate()
  const [input, setInput] = useState('')
  const [search, setSearch] = useState('')
  const [page, setPage] = useState(0)
  const [patient, setPatient] = useState<PatientOption>()
  const [date, setDate] = useState(clinicToday)
  const [start, setStart] = useState('')
  const key = useRef<{ fingerprint: string; value: string }>(undefined)
  const candidates = useQuery({
    queryKey: [...rootKey, 'candidates', search, page],
    queryFn: ({ signal }) => api.search(search, page, signal),
  })
  const availability = useQuery({
    queryKey: [...rootKey, 'availability', patient?.patientId, date],
    queryFn: ({ signal }) => api.availability(patient!.patientId, date, signal),
    enabled: Boolean(patient && date),
  })
  const booking = useMutation({
    mutationFn: ({ patientId, startAt }: { patientId: string; startAt: string }) => {
      const fingerprint = patientId + '|' + startAt
      if (key.current?.fingerprint !== fingerprint)
        key.current = { fingerprint, value: createUuid() }
      return api.book(patientId, startAt, key.current.value)
    },
    onSuccess: async (result) => {
      await refresh()
      navigate(paths.appointments + '/' + result.id, { state: { booked: true } })
    },
    onError: (error) => {
      if (error instanceof AppointmentRequestError && error.status === 409) {
        setStart('')
        void refresh()
      }
    },
  })

  return (
    <section className="space-y-5">
      <AppointmentHeading title="Registrar cita" actions={<BackToAppointments />} />
      <div className="grid gap-4 lg:grid-cols-2">
        <div className="space-y-3 rounded-xl border bg-card p-4 sm:p-5">
          <h2 className="font-semibold">Paciente</h2>
          <form
            className="flex items-end gap-2"
            onSubmit={(event) => {
              event.preventDefault()
              setSearch(input.trim())
              setPage(0)
            }}
          >
            <Field label="Buscar paciente por nombre" className="flex-1">
              <input
                className={fieldClass}
                value={input}
                maxLength={100}
                onChange={(event) => setInput(event.target.value)}
              />
            </Field>
            <Button type="submit" variant="outline">
              Buscar
            </Button>
          </form>
          {candidates.isPending && (
            <p className="text-sm text-muted-foreground" role="status">
              Cargando pacientes…
            </p>
          )}
          {candidates.isError && <ErrorNotice error={candidates.error} />}
          {candidates.data?.content.length === 0 && (
            <p className="text-sm text-muted-foreground">No hay pacientes elegibles.</p>
          )}
          <ul className="space-y-2">
            {candidates.data?.content.map((item) => (
              <li key={item.patientId}>
                <Button
                  className="w-full justify-start whitespace-normal text-left"
                  variant={patient?.patientId === item.patientId ? 'default' : 'outline'}
                  aria-pressed={patient?.patientId === item.patientId}
                  onClick={() => {
                    setPatient(item)
                    setStart('')
                    booking.reset()
                  }}
                >
                  {item.firstName} {item.lastName}
                </Button>
              </li>
            ))}
          </ul>
          {candidates.data && candidates.data.totalPages > 1 && (
            <div className="flex gap-2">
              <Button variant="outline" disabled={!page} onClick={() => setPage(page - 1)}>
                Anterior
              </Button>
              <Button
                variant="outline"
                disabled={page + 1 >= candidates.data.totalPages}
                onClick={() => setPage(page + 1)}
              >
                Siguiente
              </Button>
            </div>
          )}
        </div>
        <form
          className="space-y-4 rounded-xl border bg-card p-4 sm:p-5"
          onSubmit={(event) => {
            event.preventDefault()
            if (patient && availability.data?.availableSlots.some((item) => item.startAt === start))
              booking.mutate({ patientId: patient.patientId, startAt: start })
          }}
        >
          <h2 className="font-semibold">Horario de la cita</h2>
          {patient ? (
            <p className="break-words text-sm">
              <strong>
                {patient.firstName} {patient.lastName}
              </strong>
              <br />
              <span className="text-muted-foreground">Médico responsable</span>
              <br />
              <span>{doctorName(availability.data?.doctorId ?? patient.doctorId)}</span>
            </p>
          ) : (
            <p className="text-sm text-muted-foreground">Selecciona un paciente.</p>
          )}
          <Field label="Fecha de la cita">
            <input
              className={fieldClass}
              type="date"
              value={date}
              min={clinicToday()}
              required
              onChange={(event) => {
                setDate(event.target.value)
                setStart('')
                booking.reset()
              }}
            />
          </Field>
          {patient && date && availability.isPending && (
            <p className="text-sm text-muted-foreground" role="status">
              Consultando disponibilidad…
            </p>
          )}
          {availability.isError && <ErrorNotice error={availability.error} />}
          {availability.data && (
            <SlotPicker
              slots={availability.data.availableSlots}
              selected={start}
              onSelect={setStart}
            />
          )}
          {booking.isError && <ErrorNotice error={booking.error} />}
          <Button type="submit" disabled={!start || booking.isPending || !availability.data}>
            {booking.isPending ? 'Reservando…' : 'Confirmar reserva'}
          </Button>
        </form>
      </div>
    </section>
  )
}
