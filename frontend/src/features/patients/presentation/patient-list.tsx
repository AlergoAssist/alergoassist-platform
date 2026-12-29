import { useQuery } from '@tanstack/react-query'
import { Plus } from 'lucide-react'
import { useState, type FormEvent } from 'react'
import { generatePath, Link } from 'react-router'
import { paths } from '@/shared/navigation/paths'
import { Button } from '@/shared/ui/button'
import { Card } from '@/shared/ui/card'
import { Input } from '@/shared/ui/input'
import { OperationDialog, OperationFeedback } from '@/shared/ui/form-controls'
import { Table, TableCell, TableHead } from '@/shared/ui/table'
import { trimPatientText } from '../application/patient-forms'
import { patientError, patientKeys, usePatientWorkspace } from '../application/patient-workspace'
import { patientSorts, patientStatuses, type PatientFilters } from '../data-access/patients-api'
import { DoctorPicker, Pagination, PatientSelect, PatientStatusBadge } from './patient-controls'
import { calendarDate, statusLabels } from './patient-labels'
import { PatientDemographicsForm } from './patient-demographics'

const initialFilters: PatientFilters = {
  search: '',
  status: '',
  doctorId: '',
  sort: 'lastName,asc',
  page: 0,
  size: 20,
}
const sortLabels = [
  'Apellido (A–Z)',
  'Apellido (Z–A)',
  'Nombre (A–Z)',
  'Nombre (Z–A)',
  'Registro más reciente',
  'Registro más antiguo',
]

export function PatientsPage() {
  const { api, access } = usePatientWorkspace()
  const [filters, setFilters] = useState(initialFilters)
  const [doctorId, setDoctorId] = useState('')
  const [notice, setNotice] = useState<{ id: string }>()
  const [filterError, setFilterError] = useState('')
  const scopedFilters = {
    ...filters,
    doctorId: access.administrative && access.doctors ? filters.doctorId : '',
  }
  const list = useQuery({
    queryKey: [...patientKeys.lists, scopedFilters],
    queryFn: ({ signal }) => api.list(scopedFilters, signal),
  })

  function applyFilters(event: FormEvent<HTMLFormElement>) {
    event.preventDefault()
    const data = new FormData(event.currentTarget)
    const search = trimPatientText(String(data.get('search') ?? ''))
    if (search.includes('\0') || [...search].length > 100) {
      setFilterError('La búsqueda admite hasta 100 caracteres válidos.')
      return
    }
    setFilterError('')
    setFilters({
      search,
      status: data.get('status') as PatientFilters['status'],
      doctorId,
      sort: data.get('sort') as PatientFilters['sort'],
      page: 0,
      size: Number(data.get('size')),
    })
  }

  return (
    <div className="space-y-5">
      <header className="flex flex-wrap items-start justify-between gap-3">
        <div>
          <h1 className="text-[1.875rem] font-semibold tracking-tight">Pacientes</h1>
          <p className="text-sm text-muted-foreground">
            Directorio de pacientes y asignaciones del centro.
          </p>
        </div>
        {access.create && (
          <OperationDialog
            wide
            trigger={
              <Button>
                <Plus aria-hidden="true" /> Registrar paciente
              </Button>
            }
            title="Registrar paciente"
            description="Ingresa la identificación y los datos de contacto del paciente."
          >
            {(controls) => (
              <PatientDemographicsForm
                controls={controls}
                saved={(patient) => setNotice({ id: patient.id })}
              />
            )}
          </OperationDialog>
        )}
      </header>
      {notice && (
        <OperationFeedback success>
          Paciente registrado.{' '}
          <Link className="font-semibold underline" to={generatePath(paths.patientDetail, notice)}>
            Abrir ficha
          </Link>
        </OperationFeedback>
      )}
      <Card className="p-4 sm:p-5">
        <form
          className="grid items-start gap-3 sm:grid-cols-2 xl:grid-cols-3"
          aria-label="Filtros de pacientes"
          onSubmit={applyFilters}
          autoComplete="off"
        >
          <div className="space-y-1.5">
            <label className="block text-sm font-semibold" htmlFor="patient-search">
              Buscar por nombre
            </label>
            <Input
              id="patient-search"
              name="search"
              placeholder="Nombre o apellido"
              aria-invalid={!!filterError}
              aria-describedby={filterError ? 'patient-search-error' : undefined}
            />
            {filterError && (
              <p role="alert" id="patient-search-error" className="text-sm text-destructive">
                {filterError}
              </p>
            )}
          </div>
          <PatientSelect label="Estado" name="status">
            <option value="">Todos los estados</option>
            {patientStatuses.map((status) => (
              <option key={status} value={status}>
                {statusLabels[status]}
              </option>
            ))}
          </PatientSelect>
          <PatientSelect label="Orden" name="sort">
            {patientSorts.map((sort, index) => (
              <option key={sort} value={sort}>
                {sortLabels[index]}
              </option>
            ))}
          </PatientSelect>
          <PatientSelect label="Por página" name="size" defaultValue="20">
            {[10, 20, 50, 100].map((size) => (
              <option key={size} value={size}>
                {size}
              </option>
            ))}
          </PatientSelect>
          {access.administrative && access.doctors && (
            <DoctorPicker label="Filtrar por médico" value={doctorId} change={setDoctorId} />
          )}
          <Button
            type="submit"
            variant="outline"
            className="justify-self-start sm:self-start sm:mt-6"
          >
            Aplicar filtros
          </Button>
        </form>
      </Card>

      {list.isPending && (
        <p role="status" className="text-sm text-muted-foreground">
          Cargando pacientes…
        </p>
      )}
      {list.isError && (
        <OperationFeedback>
          {patientError(list.error)}{' '}
          <Button variant="outline" onClick={() => void list.refetch()}>
            Reintentar
          </Button>
        </OperationFeedback>
      )}
      {list.isSuccess && (
        <Card className="space-y-3 p-4 sm:p-5">
          <p className="text-sm text-muted-foreground" role="status">
            {list.data.totalElements} pacientes
          </p>
          {list.data.content.length === 0 ? (
            <p>No hay pacientes en esta página que coincidan con los filtros.</p>
          ) : (
            <Table aria-label="Directorio de pacientes">
              <thead>
                <tr>
                  <TableHead>Paciente</TableHead>
                  <TableHead>Nacimiento</TableHead>
                  <TableHead>Estado</TableHead>
                </tr>
              </thead>
              <tbody>
                {list.data.content.map((patient) => (
                  <tr className="border-b last:border-b-0" key={patient.id}>
                    <TableCell>
                      <Link
                        className="font-semibold text-primary underline-offset-4 hover:underline focus-visible:underline"
                        to={generatePath(paths.patientDetail, { id: patient.id })}
                      >
                        {patient.firstName} {patient.lastName}
                      </Link>
                    </TableCell>
                    <TableCell>{calendarDate(patient.birthDate)}</TableCell>
                    <TableCell>
                      <PatientStatusBadge status={patient.status} />
                    </TableCell>
                  </tr>
                ))}
              </tbody>
            </Table>
          )}
          <Pagination
            page={filters.page}
            pages={list.data.totalPages}
            change={(page) => setFilters((previous) => ({ ...previous, page }))}
            label="Paginación de pacientes"
          />
        </Card>
      )}
    </div>
  )
}
