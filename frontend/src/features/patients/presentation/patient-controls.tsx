import { useId, useState, type ComponentProps } from 'react'
import { Button } from '@/shared/ui/button'
import { OperationFeedback } from '@/shared/ui/form-controls'
import { cn } from '@/shared/ui/cn'
import { patientError, useDoctorPage } from '../application/patient-workspace'
import type { PatientStatus } from '../data-access/patients-api'

import { statusLabels } from './patient-labels'

export function PatientStatusBadge({ status }: { status: PatientStatus }) {
  return (
    <span
      className={cn(
        'inline-block rounded-full px-2.5 py-1 text-xs font-semibold',
        status === 'ACTIVE' ? 'bg-clinical-tint text-primary' : 'bg-muted text-muted-foreground',
      )}
    >
      {statusLabels[status]}
    </span>
  )
}

export function PatientSelect({
  label,
  error,
  children,
  className,
  ...props
}: ComponentProps<'select'> & {
  label: string
  error?: string
}) {
  const id = useId()
  return (
    <div className="min-w-0 space-y-1.5">
      <label htmlFor={id} className="block text-sm font-semibold">
        {label}
      </label>
      <select
        id={id}
        {...props}
        aria-invalid={!!error}
        aria-describedby={error ? id + '-error' : undefined}
        className={cn(
          'h-10 w-full rounded-lg border bg-background px-2 text-sm focus-visible:outline-2 focus-visible:outline-ring disabled:opacity-60',
          className,
        )}
      >
        {children}
      </select>
      {error && (
        <p id={id + '-error'} role="alert" className="text-sm text-destructive">
          {error}
        </p>
      )}
    </div>
  )
}

export function Pagination({
  page,
  pages,
  change,
  busy,
  label = 'Paginación',
}: {
  page: number
  pages: number
  change: (page: number) => void
  busy?: boolean
  label?: string
}) {
  if (pages < 2 && page === 0) return null
  return (
    <nav aria-label={label} className="flex flex-wrap items-center gap-2 text-sm">
      <Button
        type="button"
        variant="outline"
        disabled={busy || page === 0}
        onClick={() => change(page - 1)}
      >
        Anterior
      </Button>
      <span aria-live="polite">
        Página {page + 1} de {Math.max(1, pages)}
      </span>
      <Button
        type="button"
        variant="outline"
        disabled={busy || page + 1 >= pages}
        onClick={() => change(page + 1)}
      >
        Siguiente
      </Button>
    </nav>
  )
}

export function DoctorPicker({
  label,
  value,
  change,
  error,
  disabled,
  skipId,
}: {
  label: string
  value: string
  change: (id: string) => void
  error?: string
  disabled?: boolean
  skipId?: string | null
}) {
  const [page, setPage] = useState(0)
  const [selected, setSelected] = useState<{ id: string; name: string }>()
  const doctors = useDoctorPage(page, true)
  const choices = (doctors.isSuccess ? doctors.data.content : []).filter(
    (doctor) => doctor.id !== skipId,
  )
  const pages = doctors.isSuccess
    ? Math.min(10001, Math.ceil(doctors.data.totalElements / doctors.data.size))
    : 0
  return (
    <div className="space-y-2">
      <PatientSelect
        label={label}
        value={value}
        disabled={disabled || !doctors.isSuccess}
        error={error}
        onChange={(event) => {
          const id = event.target.value
          const name = event.target.selectedOptions[0]?.textContent
          if (name) setSelected({ id, name })
          change(id)
        }}
      >
        <option value="">
          {skipId === undefined && label === 'Filtrar por médico'
            ? 'Todos los médicos'
            : 'Selecciona un médico'}
        </option>
        {value && !choices.some((doctor) => doctor.id === value) && (
          <option value={value}>{selected?.id === value ? selected.name : value}</option>
        )}
        {choices.map((doctor) => (
          <option key={doctor.id} value={doctor.id}>
            {doctor.firstName} {doctor.lastName}
          </option>
        ))}
      </PatientSelect>
      {doctors.isPending && (
        <p role="status" className="text-sm text-muted-foreground">
          Cargando médicos…
        </p>
      )}
      {doctors.isError && (
        <>
          <OperationFeedback>{patientError(doctors.error, 'doctors')}</OperationFeedback>
          <Button type="button" variant="outline" onClick={() => void doctors.refetch()}>
            Consultar médicos otra vez
          </Button>
        </>
      )}
      {doctors.isSuccess && choices.length === 0 && (
        <p className="text-sm text-muted-foreground">No hay médicos disponibles en esta página.</p>
      )}
      <Pagination
        page={page}
        pages={pages}
        change={setPage}
        busy={disabled || doctors.isFetching}
        label="Paginación de médicos"
      />
    </div>
  )
}
