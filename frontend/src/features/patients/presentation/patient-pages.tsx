import { useQuery } from '@tanstack/react-query'
import { ArrowLeft } from 'lucide-react'
import { useState } from 'react'
import { Link, useParams } from 'react-router'
import { paths } from '@/shared/navigation/paths'
import { Button } from '@/shared/ui/button'
import { Card } from '@/shared/ui/card'
import { OperationDialog, OperationFeedback } from '@/shared/ui/form-controls'
import { patientAge } from '../application/patient-forms'
import {
  patientError,
  patientKeys,
  useDoctorPage,
  usePatientWorkspace,
} from '../application/patient-workspace'
import { patientIdPattern } from '../data-access/patients-api'
import { PatientAssignmentAction, PatientStatusAction } from './patient-actions'
import { calendarDate, documentLabels, sexLabels } from './patient-labels'
import { PatientStatusBadge } from './patient-controls'
import { PatientDemographicsForm } from './patient-demographics'
import { PatientHistory } from './patient-history'

export { PatientsPage } from './patient-list'

export function PatientDetailPage() {
  const { id } = useParams()
  return (
    <div className="space-y-4">
      <Button asChild variant="ghost">
        <Link to={paths.patients}>
          <ArrowLeft aria-hidden="true" /> Volver a pacientes
        </Link>
      </Button>
      {id && patientIdPattern.test(id) ? (
        <PatientRecord key={id.toLowerCase()} id={id.toLowerCase()} />
      ) : (
        <OperationFeedback>El paciente no está disponible para tu cuenta.</OperationFeedback>
      )}
    </div>
  )
}

function PatientRecord({ id }: { id: string }) {
  const { api, access } = usePatientWorkspace()
  const [notice, setNotice] = useState('')
  const detail = useQuery({
    queryKey: patientKeys.detail(id),
    queryFn: ({ signal }) => api.detail(id, signal),
  })
  const doctors = useDoctorPage(0, access.administrative && detail.isSuccess)
  const doctorName = (id: string) => {
    const doctor = doctors.isSuccess && doctors.data.content.find((doctor) => doctor.id === id)
    return doctor ? doctor.firstName + ' ' + doctor.lastName : 'ID médico · ' + id
  }

  if (detail.isPending)
    return (
      <p role="status" className="text-sm text-muted-foreground">
        Cargando ficha…
      </p>
    )
  if (detail.isError)
    return (
      <OperationFeedback>
        {patientError(detail.error)}{' '}
        <Button variant="outline" onClick={() => void detail.refetch()}>
          Reintentar
        </Button>
      </OperationFeedback>
    )

  const patient = detail.data
  const administrative = access.administrative && 'version' in patient ? patient : undefined
  const clinical = 'documentType' in patient ? patient : undefined

  return (
    <div className="space-y-5">
      <header className="flex flex-wrap items-start justify-between gap-3">
        <div className="min-w-0">
          <p className="text-sm text-muted-foreground">Ficha del paciente</p>
          <h1 className="break-words text-[1.875rem] font-semibold tracking-tight">
            {patient.firstName} {patient.lastName}
          </h1>
        </div>
        <PatientStatusBadge status={patient.status} />
      </header>
      {notice && <OperationFeedback success>{notice}</OperationFeedback>}
      {administrative && (access.update || (access.assign && patient.status === 'ACTIVE')) && (
        <div className="flex flex-wrap gap-2" role="group" aria-label="Acciones del paciente">
          {access.update && (
            <>
              <OperationDialog
                wide
                trigger={<Button variant="outline">Editar datos</Button>}
                title="Editar datos del paciente"
                description="Revisa la identificación y la información de contacto."
              >
                {(controls) => (
                  <PatientDemographicsForm
                    patient={administrative}
                    controls={controls}
                    saved={() => setNotice('Datos del paciente actualizados.')}
                  />
                )}
              </OperationDialog>
              <PatientStatusAction patient={administrative} saved={setNotice} />
            </>
          )}
          {access.assign && patient.status === 'ACTIVE' && (
            <PatientAssignmentAction patient={administrative} saved={setNotice} />
          )}
        </div>
      )}
      <Card className="space-y-4 p-4 sm:p-5">
        <h2 className="text-base font-semibold">Datos generales</h2>
        <dl className="grid gap-4 sm:grid-cols-2">
          <Data label="Fecha de nacimiento" value={calendarDate(patient.birthDate)} />
          <Data label="Edad" value={patientAge(patient.birthDate) + ' años'} />
          <Data label="Sexo registrado" value={sexLabels[patient.sex]} />
          <Data
            label="Médico asignado"
            value={patient.doctorId ? doctorName(patient.doctorId) : 'Sin asignación vigente'}
          />
          {clinical && (
            <>
              <Data label="Tipo de documento" value={documentLabels[clinical.documentType]} />
              <Data label="Número de documento" value={clinical.documentNumber} />
            </>
          )}
        </dl>
      </Card>
      {clinical && (
        <Card className="space-y-4 p-4 sm:p-5">
          <h2 className="text-base font-semibold">Contacto y responsable</h2>
          <dl className="grid gap-4 sm:grid-cols-2">
            <Data label="Correo electrónico" value={clinical.email} />
            <Data label="Teléfono" value={clinical.phone} />
            {administrative && <Data label="Dirección" value={administrative.address} />}
            <Data label="Contacto de emergencia" value={clinical.emergencyContactName} />
            <Data label="Teléfono de emergencia" value={clinical.emergencyContactPhone} />
            <Data label="Nombre del responsable" value={clinical.guardianName} />
            <Data label="Teléfono del responsable" value={clinical.guardianPhone} />
          </dl>
        </Card>
      )}
      {access.administrative && <PatientHistory id={id} doctorName={doctorName} />}
    </div>
  )
}

function Data({ label, value }: { label: string; value?: string | null }) {
  return (
    <div className="min-w-0 break-words">
      <dt className="text-sm font-medium text-muted-foreground">{label}</dt>
      <dd className="mt-0.5 text-sm">{value ?? 'Sin registrar'}</dd>
    </div>
  )
}
