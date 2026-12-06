import { LockKeyhole } from 'lucide-react'
import { Alert } from './alert'
import { Card } from './card'
import { Table, TableCell, TableHead } from './table'

type ModulePreviewProps = {
  title: string
  description: string
  columns?: readonly string[]
}

export function ModulePreview({ title, description, columns }: ModulePreviewProps) {
  return (
    <div className="space-y-6">
      <div>
        <h1 className="text-[1.875rem] font-semibold tracking-tight sm:text-4xl">{title}</h1>
        <p className="mt-2 text-sm leading-relaxed text-muted-foreground sm:text-base">
          {description}
        </p>
      </div>
      <Alert className="max-w-3xl">
        <LockKeyhole aria-hidden="true" />
        <div>
          <p className="font-semibold">Módulo en preparación</p>
          <p className="mt-1 leading-relaxed text-muted-foreground">
            Las operaciones de este módulo estarán disponibles cuando se complete su implementación.
          </p>
        </div>
      </Alert>
      {columns && (
        <Card className="overflow-hidden">
          <Table aria-label={title}>
            <thead>
              <tr>
                {columns.map((column) => (
                  <TableHead key={column}>{column}</TableHead>
                ))}
              </tr>
            </thead>
            <tbody>
              <tr>
                <TableCell
                  colSpan={columns.length}
                  className="py-8 text-center text-muted-foreground"
                >
                  El listado aún no está disponible.
                </TableCell>
              </tr>
            </tbody>
          </Table>
        </Card>
      )}
    </div>
  )
}
