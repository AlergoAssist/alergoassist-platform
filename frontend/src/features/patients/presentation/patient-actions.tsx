import { zodResolver } from '@hookform/resolvers/zod'
import { useQueryClient } from '@tanstack/react-query'
import { useState } from 'react'
import { Controller, useForm } from 'react-hook-form'
import { z } from 'zod'
import { Button } from '@/shared/ui/button'
import {
  FormActions,
  FormField,
  OperationDialog,
  OperationFeedback,
  type OperationControls,
} from '@/shared/ui/form-controls'
import { patientText } from '../application/patient-forms'
import {
  patientError,
  requiresPatientRefresh,
  usePatientWorkspace,
  useRefreshPatient,
} from '../application/patient-workspace'
import {
  patientIdPattern,
  PatientRequestError,
  type AdministrativePatient,
} from '../data-access/patients-api'
import { DoctorPicker } from './patient-controls'

export function PatientStatusAction({
  patient,
  saved,
}: {
  patient: AdministrativePatient
  saved: (text: string) => void
}) {
  const activate = patient.status === 'INACTIVE'
  const title = activate ? 'Activar paciente' : 'Desactivar paciente'
  return (
    <OperationDialog
      trigger={<Button variant="outline">{title}</Button>}
      title={title}
      description={
        activate
          ? 'El paciente quedará activo. Las asignaciones cerradas seguirán en el historial.'
          : 'El paciente quedará inactivo. Si tiene un médico asignado, la asignación se cerrará al confirmar.'
      }
    >
      {(controls) => (
        <StatusForm patient={patient} title={title} controls={controls} saved={saved} />
      )}
    </OperationDialog>
  )
}

function StatusForm({
  patient,
  title,
  controls,
  saved,
}: {
  patient: AdministrativePatient
  title: string
  controls: OperationControls
  saved: (text: string) => void
}) {
  const { api } = usePatientWorkspace()
  const refresh = useRefreshPatient()
  const [original] = useState(patient)
  const [failure, setFailure] = useState<{ text: string; refresh: boolean }>()
  const {
    register,
    handleSubmit,
    formState: { errors, isSubmitting },
  } = useForm<{ reason: string }>({
    defaultValues: { reason: '' },
    resolver: zodResolver(z.object({ reason: patientText(255, true) })),
  })
  const submit = handleSubmit(async ({ reason }) => {
    controls.setBusy(true)
    setFailure(undefined)
    const status = original.status === 'ACTIVE' ? 'INACTIVE' : 'ACTIVE'
    try {
      await api.changeStatus(original.id, { status, reason, version: original.version })
      await refresh(original.id)
      controls.close()
      saved(status === 'ACTIVE' ? 'Paciente activado.' : 'Paciente desactivado.')
    } catch (error) {
      setFailure({ text: patientError(error), refresh: requiresPatientRefresh(error) })
    } finally {
      controls.setBusy(false)
    }
  })

  return (
    <form className="space-y-4" onSubmit={submit} autoComplete="off" noValidate>
      <fieldset disabled={isSubmitting || failure?.refresh}>
        <FormField
          label="Motivo del cambio"
          registration={register('reason')}
          error={errors.reason?.message}
        />
      </fieldset>
      {failure && <OperationFeedback>{failure.text}</OperationFeedback>}
      {failure?.refresh ? (
        <Button
          type="button"
          variant="outline"
          onClick={() => {
            controls.close()
            void refresh(original.id)
          }}
        >
          Cerrar y actualizar el registro
        </Button>
      ) : (
        <FormActions close={controls.close} pending={isSubmitting} label={title} />
      )}
    </form>
  )
}

export function PatientAssignmentAction({
  patient,
  saved,
}: {
  patient: AdministrativePatient
  saved: (text: string) => void
}) {
  const title = patient.doctorId ? 'Reasignar médico' : 'Asignar médico'
  return (
    <OperationDialog
      trigger={<Button>{title}</Button>}
      title={title}
      description={
        patient.doctorId
          ? 'La asignación actual se cerrará al confirmar el cambio de médico.'
          : 'Selecciona un médico disponible para iniciar la asignación.'
      }
    >
      {(controls) => (
        <AssignmentForm patient={patient} title={title} controls={controls} saved={saved} />
      )}
    </OperationDialog>
  )
}

function AssignmentForm({
  patient,
  title,
  controls,
  saved,
}: {
  patient: AdministrativePatient
  title: string
  controls: OperationControls
  saved: (text: string) => void
}) {
  const { api } = usePatientWorkspace()
  const cache = useQueryClient()
  const refresh = useRefreshPatient()
  const [original] = useState(patient)
  const [failure, setFailure] = useState<{ text: string; refresh: boolean }>()
  const {
    register,
    control,
    handleSubmit,
    setValue,
    formState: { errors, isSubmitting },
  } = useForm<{ doctorId: string; reason: string }>({
    defaultValues: { doctorId: '', reason: '' },
    resolver: zodResolver(
      z.object({
        doctorId: z.string().regex(patientIdPattern, 'Selecciona un médico disponible.'),
        reason: patientText(255, !!original.doctorId),
      }),
    ),
  })
  const submit = handleSubmit(async ({ doctorId, reason }) => {
    controls.setBusy(true)
    setFailure(undefined)
    try {
      await api.assign(original.id, { doctorId, reason: reason || null, version: original.version })
      await refresh(original.id)
      controls.close()
      saved(original.doctorId ? 'Médico reasignado.' : 'Médico asignado.')
    } catch (error) {
      if (error instanceof PatientRequestError && error.status === 422) {
        setValue('doctorId', '')
        void cache.invalidateQueries({ queryKey: ['patients', 'doctors'] })
      }
      const unknownOutcome =
        !(error instanceof PatientRequestError) || error.status === 0 || error.status >= 500
      setFailure({
        text: patientError(error, 'assignment'),
        refresh: requiresPatientRefresh(error) || unknownOutcome,
      })
    } finally {
      controls.setBusy(false)
    }
  })
  return (
    <form className="space-y-4" onSubmit={submit} autoComplete="off" noValidate>
      <fieldset disabled={isSubmitting || failure?.refresh} className="space-y-4">
        <Controller
          control={control}
          name="doctorId"
          render={({ field }) => (
            <DoctorPicker
              label="Médico disponible"
              value={field.value}
              change={field.onChange}
              error={errors.doctorId?.message}
              skipId={original.doctorId}
              disabled={isSubmitting || failure?.refresh}
            />
          )}
        />
        <FormField
          label={original.doctorId ? 'Motivo de la reasignación' : 'Motivo (opcional)'}
          registration={register('reason')}
          error={errors.reason?.message}
        />
      </fieldset>
      {failure && <OperationFeedback>{failure.text}</OperationFeedback>}
      {failure?.refresh ? (
        <Button
          type="button"
          variant="outline"
          onClick={() => {
            controls.close()
            void refresh(original.id)
          }}
        >
          Cerrar y actualizar el registro
        </Button>
      ) : (
        <FormActions close={controls.close} pending={isSubmitting} label={title} />
      )}
    </form>
  )
}
