import type { ComponentProps, ReactNode } from 'react'
import { CalendarDays, CircleAlert } from 'lucide-react'
import { Link } from 'react-router'
import { Alert } from '@/shared/ui/alert'
import { Button } from '@/shared/ui/button'
import { paths } from '@/shared/navigation/paths'
import { cn } from '@/shared/ui/cn'
import { appointmentMessage, statusLabels, timeOf } from '../application/appointment-workspace'
import type { Slot, Status } from '../data-access/appointments-api'

export const fieldClass =
  'min-h-10 min-w-0 rounded-lg border border-input bg-card px-3 py-2 text-sm outline-none focus-visible:ring-2 focus-visible:ring-ring'

export function AppointmentHeading({ title, actions }: { title: string; actions?: ReactNode }) {
  return (
    <header className="flex flex-wrap items-center justify-between gap-3">
      <h1 className="flex items-center gap-3 text-3xl font-semibold tracking-tight">
        <span className="grid size-11 shrink-0 place-items-center rounded-xl bg-clinical-tint text-primary">
          <CalendarDays className="size-5" aria-hidden="true" />
        </span>
        {title}
      </h1>
      {actions && <div className="flex flex-wrap gap-2">{actions}</div>}
    </header>
  )
}

export function BackToAppointments() {
  return (
    <Button asChild variant="outline">
      <Link to={paths.appointments}>Volver a la agenda</Link>
    </Button>
  )
}

export function ErrorNotice({ error }: { error: unknown }) {
  return (
    <Alert role="alert">
      <CircleAlert aria-hidden="true" />
      <p>{appointmentMessage(error)}</p>
    </Alert>
  )
}

export function Field({ label, children, ...props }: ComponentProps<'label'> & { label: string }) {
  return (
    <label {...props} className={cn('grid min-w-0 gap-1.5 text-sm font-medium', props.className)}>
      <span>{label}</span>
      {children}
    </label>
  )
}

const badgeColors: Partial<Record<Status, string>> = {
  CONFIRMED: 'bg-clinical-tint text-primary',
  CANCELLED: 'bg-rose-50 text-rose-800',
  WAITING: 'bg-amber-50 text-amber-800',
  IN_CONSULTATION: 'bg-sky-50 text-sky-800',
}

export function StatusBadge({ status }: { status: Status }) {
  return (
    <span
      className={cn(
        'w-fit rounded-full px-2.5 py-1 text-xs font-semibold',
        badgeColors[status] ?? 'bg-muted text-foreground',
      )}
    >
      {statusLabels[status]}
    </span>
  )
}

export function SlotPicker({
  slots,
  selected,
  onSelect,
}: {
  slots: Slot[]
  selected: string
  onSelect: (startAt: string) => void
}) {
  if (!slots.length)
    return (
      <p className="text-sm text-muted-foreground" role="status">
        No hay horarios disponibles.
      </p>
    )
  return (
    <fieldset className="space-y-2">
      <legend className="text-sm font-semibold">Horarios disponibles</legend>
      <div className="grid grid-cols-2 gap-2 sm:grid-cols-3 xl:grid-cols-4">
        {slots.map((slot) => (
          <Button
            key={slot.startAt}
            variant={slot.startAt === selected ? 'default' : 'outline'}
            onClick={() => onSelect(slot.startAt)}
            aria-pressed={slot.startAt === selected}
          >
            {timeOf(slot.startAt)}–{timeOf(slot.endAt)}
          </Button>
        ))}
      </div>
    </fieldset>
  )
}
