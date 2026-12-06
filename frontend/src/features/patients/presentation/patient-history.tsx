import { useQuery } from '@tanstack/react-query'
import { useState } from 'react'
import { Button } from '@/shared/ui/button'
import { Card } from '@/shared/ui/card'
import { OperationFeedback } from '@/shared/ui/form-controls'
import { patientError, patientKeys, usePatientWorkspace } from '../application/patient-workspace'
import { clinicDateTime } from './patient-labels'
import { Pagination } from './patient-controls'

export function PatientHistory({
  id,
  doctorName,
}: {
  id: string
  doctorName: (id: string) => string
}) {
  const { api } = usePatientWorkspace()
  const [page, setPage] = useState(0)
  const history = useQuery({
    queryKey: [...patientKeys.history(id), page],
    queryFn: ({ signal }) => api.history(id, page, 20, signal),
  })
  return (
    <Card className="space-y-3 p-4 sm:p-5">
      <h2 className="text-base font-semibold">Historial de asignaciones</h2>
      {history.isPending && (
        <p role="status" className="text-sm text-muted-foreground">
          Cargando historial…
        </p>
      )}
      {history.isError && (
        <OperationFeedback>
          {patientError(history.error)}{' '}
          <Button variant="outline" onClick={() => void history.refetch()}>
            Reintentar historial
          </Button>
        </OperationFeedback>
      )}
      {history.isSuccess && (
        <>
          {history.data.content.length === 0 ? (
            <p>No hay asignaciones registradas en esta página.</p>
          ) : (
            <ol className="divide-y border-y">
              {history.data.content.map((row) => (
                <li
                  key={row.id}
                  className="grid gap-1 py-3 text-sm sm:grid-cols-[minmax(0,1fr)_minmax(0,1fr)]"
                >
                  <div className="break-words">
                    <p className="font-semibold">{doctorName(row.doctorId)}</p>
                    <p className="text-muted-foreground">{row.active ? 'Vigente' : 'Cerrada'}</p>
                  </div>
                  <div className="min-w-0 space-y-1 break-words">
                    <p>Inicio · {clinicDateTime(row.assignedAt)}</p>
                    {row.assignmentReason && <p>Motivo de asignación · {row.assignmentReason}</p>}
                    {row.endedAt && <p>Fin · {clinicDateTime(row.endedAt)}</p>}
                    {row.endReason && <p>Motivo de cierre · {row.endReason}</p>}
                  </div>
                </li>
              ))}
            </ol>
          )}
          <Pagination
            page={page}
            pages={history.data.totalPages}
            change={setPage}
            label="Paginación del historial"
          />
        </>
      )}
    </Card>
  )
}
