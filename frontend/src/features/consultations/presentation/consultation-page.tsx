import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { useEffect, useMemo, useState } from 'react'
import { Link, useParams } from 'react-router'
import { useSession } from '../../auth/application/session-context'
import {
  emptyConsultationForm,
  otherReason,
  parseConsultationFields,
  reasonOptions,
  serializeConsultationForm,
  symptomGroups,
  type ConsultationForm,
} from '../application/consultation-form'
import { consultationGrpc, ConsultationGrpcError, type Consultation } from '../data-access/consultation-grpc'
import { localDateLabel, rootKey, statusLabels, useAppointmentWorkspace } from '../../appointments/application/appointment-workspace'
import { AppointmentHeading, ErrorNotice, fieldClass } from '../../appointments/presentation/appointment-ui'
import { Button } from '@/shared/ui/button'
import { Card } from '@/shared/ui/card'
import { paths } from '@/shared/navigation/paths'

const consultationStatusLabels = { DRAFT: 'Borrador', COMPLETED: 'Finalizada' } as const

export function ConsultationPage() {
  const { id = '' } = useParams()
  const { grpcRequest } = useSession()
  const { api, doctorName } = useAppointmentWorkspace()
  const queryClient = useQueryClient()
  const appointment = useQuery({ queryKey: [...rootKey, 'detail', id], queryFn: ({ signal }) => api.detail(id, signal) })
  const patient = useQuery({
    queryKey: [...rootKey, 'name', id],
    queryFn: ({ signal }) => api.patient(id, signal),
    enabled: appointment.isSuccess,
  })
  const [consultation, setConsultation] = useState<Consultation>()
  const [form, setForm] = useState<ConsultationForm>(() => emptyConsultationForm())
  const [error, setError] = useState<unknown>()
  const [saved, setSaved] = useState(false)
  const client = useMemo(() => consultationGrpc(grpcRequest), [grpcRequest])

  const applyConsultation = (value: Consultation) => {
    setConsultation(value)
    setForm(parseConsultationFields(value.fields))
    setSaved(false)
  }
  const save = useMutation({
    mutationFn: () => client.updateDraft(consultation?.id ?? '', consultation?.version ?? 0, serializeConsultationForm(form)),
    onSuccess: (value) => { applyConsultation(value); setSaved(true); setError(undefined) },
    onError: setError,
  })
  const complete = useMutation({
    mutationFn: () => client.complete(consultation?.id ?? '', consultation?.version ?? 0, serializeConsultationForm(form)),
    onSuccess: async (value) => { applyConsultation(value); setError(undefined); await queryClient.invalidateQueries({ queryKey: [...rootKey, 'detail', id] }) },
    onError: setError,
  })
  const start = useMutation({
    mutationFn: () => client.createDraft(id, serializeConsultationForm(form)),
    onSuccess: (value) => { applyConsultation(value); setError(undefined) },
    onError: setError,
  })

  useEffect(() => {
    if (appointment.data?.status === 'IN_CONSULTATION' || appointment.data?.status === 'COMPLETED') {
      void client.createDraft(id, serializeConsultationForm(emptyConsultationForm())).then(applyConsultation).catch(setError)
    }
  }, [appointment.data?.status, client, id])

  if (appointment.isPending) return <p role="status">Cargando cita…</p>
  if (appointment.isError || !appointment.data) return <ErrorNotice error={appointment.error} />
  const item = appointment.data
  const readonly = consultation?.status === 'COMPLETED'
  const busy = start.isPending || save.isPending || complete.isPending
  const stateLabel = consultation ? consultationStatusLabels[consultation.status] : statusLabels[item.status]

  return (
    <section className="space-y-5">
      <AppointmentHeading title="Atención médica" actions={<Button variant="outline" asChild><Link to={paths.appointmentDetail.replace(':id', id)}>Volver a la cita</Link></Button>} />
      <Card className="p-4 sm:p-5">
        <dl className="grid gap-4 sm:grid-cols-2 lg:grid-cols-4">
          <Info label="Paciente" value={patient.data ? `${patient.data.firstName} ${patient.data.lastName}` : item.patientId} />
          <Info label="Médico responsable" value={doctorName(item.doctorId)} />
          <Info label="Estado" value={stateLabel} />
          <Info label="Fecha programada" value={`${localDateLabel(item.startAt.slice(0, 10))} · ${item.startAt.slice(11, 16)}`} />
          {consultation?.startedAt && <Info label="Fecha real de atención" value={dateTimeLabel(consultation.startedAt)} />}
          {consultation?.completedAt && <Info label="Finalizada" value={dateTimeLabel(consultation.completedAt)} />}
        </dl>
        {consultation && <div className="mt-4"><span className="w-fit rounded-full bg-clinical-tint px-2.5 py-1 text-xs font-semibold text-primary">{stateLabel}</span></div>}
      </Card>
      {!consultation && item.status === 'WAITING' && <Button onClick={() => start.mutate()} disabled={busy}>{start.isPending ? 'Iniciando…' : 'Iniciar consulta'}</Button>}
      {consultation && <ConsultationForm form={form} readonly={readonly} busy={busy} saved={saved} onChange={(value) => { setForm(value); setSaved(false) }} onSave={() => save.mutate()} onComplete={() => { if (window.confirm('¿Finalizar esta consulta? Esta acción no se puede deshacer.')) complete.mutate() }} />}
      {error !== undefined && <ConsultationError error={error} />}
    </section>
  )
}

function Info({ label, value }: { label: string; value: string }) {
  return <div><dt className="text-sm text-muted-foreground">{label}</dt><dd className="break-words font-medium">{value}</dd></div>
}

function dateTimeLabel(value: string) {
  return `${localDateLabel(value.slice(0, 10))} · ${value.slice(11, 16)}`
}

function ConsultationError({ error }: { error: unknown }) {
  const message = error instanceof ConsultationGrpcError
    ? error.code === 'PERMISSION_DENIED' ? 'No tienes permiso para gestionar esta consulta.'
      : error.code === 'DEADLINE_EXCEEDED' ? 'La consulta tardó demasiado. Intenta de nuevo.'
        : 'El servicio de consultas no pudo completar la solicitud. Intenta de nuevo.'
    : 'El servicio de consultas no pudo completar la solicitud. Intenta de nuevo.'
  return <p role="alert" className="text-sm text-destructive">{message}</p>
}

function ConsultationForm({ form, readonly, busy, saved, onChange, onSave, onComplete }: { form: ConsultationForm; readonly: boolean; busy: boolean; saved: boolean; onChange: (value: ConsultationForm) => void; onSave: () => void; onComplete: () => void }) {
  const set = <K extends keyof ConsultationForm>(key: K, value: ConsultationForm[K]) => onChange({ ...form, [key]: value })
  if (readonly) return <ReadOnlySummary form={form} />
  return <div className="space-y-4">
    <Card className="space-y-5 p-4 sm:p-5">
      <SectionTitle title="Motivo y síntomas" />
      <div className="grid gap-5 lg:grid-cols-2">
        <label className="grid gap-1.5 text-sm font-medium"><span>Motivo de consulta</span><select className={fieldClass + ' w-full'} value={form.reasonOption} onChange={(event) => set('reasonOption', event.target.value)}><option value="">Seleccione un motivo</option>{reasonOptions.map((option) => <option key={option} value={option}>{option}</option>)}<option value={otherReason}>Otro motivo</option></select></label>
        {form.reasonOption === otherReason && <label className="grid gap-1.5 text-sm font-medium"><span>Motivo personalizado</span><input className={fieldClass + ' w-full'} maxLength={3980} value={form.customReason} onChange={(event) => set('customReason', event.target.value)} /></label>}
      </div>
      <fieldset className="space-y-4"><legend className="text-sm font-medium">Síntomas</legend><div className="grid gap-4 sm:grid-cols-2">{symptomGroups.map((group) => <fieldset key={group.label} className="space-y-2 rounded-lg border p-3"><legend className="px-1 text-sm font-semibold">{group.label}</legend>{group.options.map((option) => <label className="flex items-center gap-2 text-sm" key={option}><input type="checkbox" checked={form.symptoms.includes(option)} onChange={(event) => set('symptoms', event.target.checked ? [...form.symptoms, option] : form.symptoms.filter((value) => value !== option))} />{option}</label>)}</fieldset>)}</div></fieldset>
      <label className="grid gap-1.5 text-sm font-medium"><span>Síntomas adicionales, duración, frecuencia e intensidad</span><textarea className={fieldClass + ' min-h-24 w-full'} maxLength={3600} value={form.additionalSymptoms} onChange={(event) => set('additionalSymptoms', event.target.value)} /></label>
    </Card>
    <Card className="space-y-5 p-4 sm:p-5"><SectionTitle title="Evaluación médica" /><ClinicalTextArea label="Observaciones" value={form.observations} onChange={(value) => set('observations', value)} /><ClinicalTextArea label="Diagnóstico" value={form.diagnosis} onChange={(value) => set('diagnosis', value)} /></Card>
    <Card className="space-y-5 p-4 sm:p-5"><SectionTitle title="Plan de atención" /><ClinicalTextArea label="Tratamiento" value={form.treatment} onChange={(value) => set('treatment', value)} /><ClinicalTextArea label="Recomendaciones" value={form.recommendations} onChange={(value) => set('recommendations', value)} /><div className="flex flex-wrap items-center gap-2"><Button onClick={onSave} disabled={busy}>{busy ? 'Guardando…' : 'Guardar borrador'}</Button><Button variant="outline" onClick={onComplete} disabled={busy}>Finalizar consulta</Button>{saved && <p role="status" className="text-sm text-muted-foreground">Borrador guardado correctamente</p>}</div></Card>
  </div>
}

function SectionTitle({ title }: { title: string }) {
  return <h2 className="text-lg font-semibold tracking-tight">{title}</h2>
}

function ClinicalTextArea({ label, value, onChange }: { label: string; value: string; onChange: (value: string) => void }) {
  return <label className="grid gap-1.5 text-sm font-medium"><span>{label}</span><textarea className={fieldClass + ' min-h-28 w-full'} maxLength={4000} value={value} onChange={(event) => onChange(event.target.value)} /></label>
}

function ReadOnlySummary({ form }: { form: ConsultationForm }) {
  const reason = form.reasonOption === otherReason ? form.customReason : form.reasonOption
  return <div className="space-y-4"><SummarySection title="Motivo y síntomas"><SummaryField label="Motivo de consulta" value={reason} /><SummaryField label="Síntomas" value={form.symptoms.join(', ')} /><SummaryField label="Síntomas adicionales" value={form.additionalSymptoms} /></SummarySection><SummarySection title="Evaluación médica"><SummaryField label="Observaciones" value={form.observations} /><SummaryField label="Diagnóstico" value={form.diagnosis} /></SummarySection><SummarySection title="Plan de atención"><SummaryField label="Tratamiento" value={form.treatment} /><SummaryField label="Recomendaciones" value={form.recommendations} /><p className="text-sm text-muted-foreground">Consulta finalizada. Solo lectura.</p></SummarySection></div>
}

function SummarySection({ title, children }: { title: string; children: React.ReactNode }) {
  return <Card className="space-y-4 p-4 sm:p-5"><SectionTitle title={title} /><div className="grid gap-4 lg:grid-cols-2">{children}</div></Card>
}

function SummaryField({ label, value }: { label: string; value: string }) {
  return <div><dt className="text-sm text-muted-foreground">{label}</dt><dd className="whitespace-pre-wrap text-sm">{value || '—'}</dd></div>
}
