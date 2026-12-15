import type { ClinicalFields } from '../data-access/consultation-grpc'

export const reasonOptions = [
  'Primera consulta alergológica',
  'Consulta de seguimiento',
  'Alergia respiratoria',
  'Alergia alimentaria',
  'Alergia cutánea',
  'Alergia a medicamentos',
  'Evaluación de pruebas alérgicas',
  'Control de tratamiento',
] as const

export const otherReason = 'OTHER'

export const symptomGroups = [
  {
    label: 'Respiratorios',
    options: ['estornudos', 'congestión nasal', 'secreción nasal', 'tos', 'dificultad respiratoria', 'sibilancias'],
  },
  {
    label: 'Cutáneos',
    options: ['picazón', 'urticaria', 'enrojecimiento', 'erupción', 'hinchazón'],
  },
  {
    label: 'Oculares',
    options: ['lagrimeo', 'picazón', 'enrojecimiento ocular'],
  },
  {
    label: 'Digestivos',
    options: ['dolor abdominal', 'náuseas', 'vómitos', 'diarrea'],
  },
] as const

export type ConsultationForm = {
  reasonOption: string
  customReason: string
  symptoms: string[]
  additionalSymptoms: string
  observations: string
  diagnosis: string
  treatment: string
  recommendations: string
  legacyReason?: string
  legacySymptoms?: string
}

const reasonPrefix = 'Otro motivo: '
const additionalPrefix = 'Síntomas adicionales: '

export function emptyConsultationForm(): ConsultationForm {
  return {
    reasonOption: '',
    customReason: '',
    symptoms: [],
    additionalSymptoms: '',
    observations: '',
    diagnosis: '',
    treatment: '',
    recommendations: '',
  }
}

function parseReason(value: string) {
  if (reasonOptions.includes(value as (typeof reasonOptions)[number])) {
    return { reasonOption: value, customReason: '' }
  }
  if (value.startsWith(reasonPrefix)) {
    return { reasonOption: otherReason, customReason: value.slice(reasonPrefix.length) }
  }
  return { reasonOption: otherReason, customReason: value, legacyReason: value }
}

function parseSymptoms(value: string) {
  const symptoms: string[] = []
  let additionalSymptoms = ''
  let structured = false
  for (const line of value.split(/\r?\n/u)) {
    const additional = line.startsWith(additionalPrefix)
    if (additional) {
      structured = true
      additionalSymptoms = line.slice(additionalPrefix.length)
      continue
    }
    const separator = line.indexOf(':')
    const group = separator > 0 ? symptomGroups.find((item) => item.label === line.slice(0, separator)) : undefined
    if (!group) continue
    structured = true
    symptoms.push(...line.slice(separator + 1).split(',').map((item) => item.trim()).filter(Boolean))
  }
  if (!structured) return { symptoms: [], additionalSymptoms: value, legacySymptoms: value }
  return { symptoms, additionalSymptoms }
}

export function parseConsultationFields(fields: ClinicalFields): ConsultationForm {
  return {
    ...emptyConsultationForm(),
    ...parseReason(fields.reason),
    ...parseSymptoms(fields.symptoms),
    observations: fields.observations,
    diagnosis: fields.diagnosis,
    treatment: fields.treatment,
    recommendations: fields.recommendations,
  }
}

function serializeReason(form: ConsultationForm) {
  if (form.reasonOption !== otherReason) return form.reasonOption
  if (form.legacyReason !== undefined && form.customReason === form.legacyReason) return form.legacyReason
  return reasonPrefix + form.customReason.trim()
}

function serializeSymptoms(form: ConsultationForm) {
  if (form.legacySymptoms !== undefined && form.symptoms.length === 0 && form.additionalSymptoms === form.legacySymptoms)
    return form.legacySymptoms
  const lines = symptomGroups
    .map((group) => {
      const selected = group.options.filter((option) => form.symptoms.includes(option))
      return selected.length ? `${group.label}: ${selected.join(', ')}` : ''
    })
    .filter(Boolean)
  if (form.additionalSymptoms.trim()) lines.push(additionalPrefix + form.additionalSymptoms.trim())
  return lines.join('\n')
}

export function serializeConsultationForm(form: ConsultationForm): ClinicalFields {
  return {
    reason: serializeReason(form),
    symptoms: serializeSymptoms(form),
    observations: form.observations,
    diagnosis: form.diagnosis,
    treatment: form.treatment,
    recommendations: form.recommendations,
  }
}
