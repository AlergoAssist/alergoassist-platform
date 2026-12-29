import { describe, expect, it } from 'vitest'
import {
  emptyConsultationForm,
  otherReason,
  parseConsultationFields,
  serializeConsultationForm,
} from './consultation-form'

describe('consultation form serialization', () => {
  it('round-trips structured reasons, grouped symptoms and additional details', () => {
    const form = {
      ...emptyConsultationForm(),
      reasonOption: otherReason,
      customReason: 'Exposición laboral',
      symptoms: ['estornudos', 'urticaria', 'diarrea'],
      additionalSymptoms: 'Dos semanas, diaria, intensidad moderada',
      observations: 'Observación sintética',
      diagnosis: 'Diagnóstico sintético',
      treatment: 'Tratamiento sintético',
      recommendations: 'Recomendaciones sintéticas',
    }

    const restored = parseConsultationFields(serializeConsultationForm(form))

    expect(restored).toMatchObject(form)
  })

  it('preserves legacy free text without rewriting it', () => {
    const fields = {
      reason: 'Texto libre histórico del motivo',
      symptoms: 'Síntomas históricos sin formato',
      observations: 'Observación anterior',
      diagnosis: '',
      treatment: '',
      recommendations: '',
    }

    const restored = parseConsultationFields(fields)

    expect(serializeConsultationForm(restored)).toEqual(fields)
  })
})
