import { zodResolver } from '@hookform/resolvers/zod'
import { useState } from 'react'
import { useForm, useWatch } from 'react-hook-form'
import {
  FormActions,
  FormField,
  OperationFeedback,
  type OperationControls,
} from '@/shared/ui/form-controls'
import { Button } from '@/shared/ui/button'
import {
  demographicFields,
  demographicsSchema,
  patientAge,
  patientDemographics,
  type DemographicFields,
} from '../application/patient-forms'
import {
  patientError,
  requiresPatientRefresh,
  usePatientWorkspace,
  useRefreshPatient,
} from '../application/patient-workspace'
import {
  documentTypes,
  patientSexes,
  type AdministrativePatient,
} from '../data-access/patients-api'
import { documentLabels, sexLabels } from './patient-labels'
import { PatientSelect } from './patient-controls'

export function PatientDemographicsForm({
  patient,
  controls,
  saved,
}: {
  patient?: AdministrativePatient
  controls: OperationControls
  saved: (patient: AdministrativePatient) => void
}) {
  const { api } = usePatientWorkspace()
  const refresh = useRefreshPatient()
  const [failure, setFailure] = useState<{ text: string; stale?: boolean }>()
  // Keep the edit version captured when the dialog opened, including across background refetches.
  const [initial] = useState(patient)
  const {
    register,
    control,
    handleSubmit,
    formState: { errors, isSubmitting },
  } = useForm<DemographicFields>({
    defaultValues: demographicFields(initial),
    resolver: zodResolver(demographicsSchema),
  })
  const birthDate = useWatch({ control, name: 'birthDate' })
  const minor = !!birthDate && patientAge(birthDate) >= 0 && patientAge(birthDate) < 18

  const submit = handleSubmit(async (values) => {
    setFailure(undefined)
    controls.setBusy(true)
    try {
      const data = patientDemographics(values)
      const updated = initial
        ? await api.update(initial.id, { ...data, version: initial.version })
        : await api.create(data)
      await refresh(updated.id)
      controls.close()
      saved(updated)
    } catch (error) {
      setFailure({ text: patientError(error), stale: !!initial && requiresPatientRefresh(error) })
    } finally {
      controls.setBusy(false)
    }
  })

  const field = (name: keyof DemographicFields, label: string, type?: string) => (
    <FormField
      label={label}
      registration={register(name)}
      error={errors[name]?.message}
      type={type}
    />
  )

  return (
    <form className="space-y-5" autoComplete="off" onSubmit={submit} noValidate>
      <fieldset disabled={isSubmitting || failure?.stale} className="grid gap-4 sm:grid-cols-2">
        <legend className="mb-2 text-sm font-semibold text-primary">Identificación</legend>
        <PatientSelect
          label="Tipo de documento"
          {...register('documentType')}
          error={errors.documentType?.message}
        >
          {documentTypes.map((type) => (
            <option key={type} value={type}>
              {documentLabels[type]}
            </option>
          ))}
        </PatientSelect>
        {field('documentNumber', 'Número de documento')}
        {field('firstName', 'Nombre')}
        {field('lastName', 'Apellido')}
        {field('birthDate', 'Fecha de nacimiento', 'date')}
        <PatientSelect label="Sexo registrado" {...register('sex')} error={errors.sex?.message}>
          {patientSexes.map((sex) => (
            <option key={sex} value={sex}>
              {sexLabels[sex]}
            </option>
          ))}
        </PatientSelect>
      </fieldset>
      <fieldset disabled={isSubmitting || failure?.stale} className="grid gap-4 sm:grid-cols-2">
        <legend className="mb-2 text-sm font-semibold text-primary">Contacto</legend>
        {field('email', 'Correo electrónico', 'email')}
        {field('phone', 'Teléfono', 'tel')}
        <div className="sm:col-span-2">{field('address', 'Dirección')}</div>
        {field('emergencyContactName', 'Contacto de emergencia')}
        {field('emergencyContactPhone', 'Teléfono de emergencia', 'tel')}
      </fieldset>
      <fieldset disabled={isSubmitting || failure?.stale} className="grid gap-4 sm:grid-cols-2">
        <legend className="mb-2 text-sm font-semibold text-primary">
          Responsable del paciente {minor ? '(obligatorio para menores)' : '(si corresponde)'}
        </legend>
        {field('guardianName', 'Nombre del responsable')}
        {field('guardianPhone', 'Teléfono del responsable', 'tel')}
      </fieldset>
      {failure && <OperationFeedback>{failure.text}</OperationFeedback>}
      {failure?.stale && initial ? (
        <Button
          type="button"
          variant="outline"
          onClick={() => {
            controls.close()
            void refresh(initial.id)
          }}
        >
          Cerrar y actualizar el registro
        </Button>
      ) : (
        <FormActions
          close={controls.close}
          pending={isSubmitting}
          label={initial ? 'Guardar cambios' : 'Registrar paciente'}
        />
      )}
    </form>
  )
}
