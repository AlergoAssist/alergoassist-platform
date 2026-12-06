import { LockKeyhole } from 'lucide-react'
import { Link } from 'react-router'
import { paths } from '@/shared/navigation/paths'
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
          <p className="font-semibold">Acceso pendiente</p>
          <p className="mt-1 leading-relaxed text-muted-foreground">
            El módulo se habilitará después de integrar la autenticación y sus permisos.
          </p>
          <Link
            to={paths.signIn}
            className="mt-2 inline-block rounded-sm font-semibold text-primary underline underline-offset-4"
          >
            Consultar acceso
          </Link>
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
