import type { ComponentProps } from 'react'
import { cn } from './cn'

export function Alert({ className, ...props }: ComponentProps<'div'>) {
  return (
    <div
      data-slot="alert"
      className={cn(
        'grid grid-cols-[1.25rem_minmax(0,1fr)] items-start gap-3 rounded-xl border bg-card px-4 py-4 text-sm [&>svg]:mt-0.5 [&>svg]:size-5 [&>svg]:text-primary',
        className,
      )}
      {...props}
    />
  )
}
