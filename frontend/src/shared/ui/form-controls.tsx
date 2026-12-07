import { CircleAlert, CircleCheck } from 'lucide-react'
import { useId, useState, type ReactElement, type ReactNode } from 'react'
import type { UseFormRegisterReturn } from 'react-hook-form'
import { Alert } from './alert'
import { Button } from './button'
import { Dialog, DialogContent, DialogDescription, DialogTitle, DialogTrigger } from './dialog'
import { Input } from './input'

export function OperationFeedback({
  children,
  success = false,
}: {
  children: ReactNode
  success?: boolean
}) {
  return (
    <Alert
      role={success ? 'status' : 'alert'}
      className={success ? 'bg-clinical-tint' : 'border-destructive/30 [&>svg]:text-destructive'}
    >
      {success ? <CircleCheck aria-hidden="true" /> : <CircleAlert aria-hidden="true" />}
      <div>{children}</div>
    </Alert>
  )
}

export function FormField({
  label,
  registration,
  error,
  type = 'text',
  autoComplete,
}: {
  label: string
  registration: UseFormRegisterReturn
  error?: string
  type?: string
  autoComplete?: string
}) {
  const id = useId()
  return (
    <div className="min-w-0 space-y-1.5">
      <label htmlFor={id} className="block text-sm font-semibold">
        {label}
      </label>
      <Input
        id={id}
        type={type}
        autoComplete={autoComplete}
        aria-invalid={!!error}
        aria-describedby={error ? id + '-error' : undefined}
        {...registration}
      />
      {error && (
        <p id={id + '-error'} role="alert" className="text-sm text-destructive">
          {error}
        </p>
      )}
    </div>
  )
}

export type OperationControls = { close: () => void; setBusy: (busy: boolean) => void }

export function OperationDialog({
  trigger,
  title,
  description,
  wide = false,
  children,
}: {
  trigger: ReactElement
  title: string
  description: string
  wide?: boolean
  children: (controls: OperationControls) => ReactNode
}) {
  const [open, setOpen] = useState(false)
  const [busy, setBusy] = useState(false)
  return (
    <Dialog
      open={open}
      onOpenChange={(next) => {
        if (!busy) setOpen(next)
      }}
    >
      <DialogTrigger asChild>{trigger}</DialogTrigger>
      <DialogContent className={wide ? 'w-[min(42rem,calc(100%-2rem))]' : undefined}>
        <DialogTitle>{title}</DialogTitle>
        <DialogDescription>{description}</DialogDescription>
        {open && children({ close: () => setOpen(false), setBusy })}
      </DialogContent>
    </Dialog>
  )
}

export function FormActions({
  close,
  pending,
  label,
}: {
  close: () => void
  pending: boolean
  label: string
}) {
  return (
    <div className="flex flex-wrap justify-end gap-2">
      <Button type="button" variant="outline" onClick={close} disabled={pending}>
        Cancelar
      </Button>
      <Button type="submit" disabled={pending}>
        {pending ? 'Guardando…' : label}
      </Button>
    </div>
  )
}
