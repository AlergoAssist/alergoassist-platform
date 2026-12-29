import { z } from 'zod'
import {
  documentTypes,
  patientSexes,
  type ClinicalPatient,
  type PatientDemographics,
} from '../data-access/patients-api'

const unicodeWhitespace = /^\p{White_Space}+|\p{White_Space}+$/gu
export const trimPatientText = (value: string) => value.replace(unicodeWhitespace, '')
const length = (value: string) => [...value].length

export function patientText(max: number, required = false) {
  return z
    .string()
    .transform(trimPatientText)
    .refine(
      (value) => !value.includes('\0') && length(value) <= max,
      'Usa hasta ' + max + ' caracteres válidos.',
    )
    .refine((value) => !required || !!value, 'Este campo es obligatorio.')
}

const phonePattern = /^\+?(?:[0-9]+|\([0-9]+\))(?:[ .-]?(?:[0-9]+|\([0-9]+\)))*$/
const phone = patientText(30).refine((value) => {
  const digits = value.replace(/[^0-9]/g, '').length
  return !value || (digits >= 7 && digits <= 15 && phonePattern.test(value))
}, 'Ingresa un teléfono válido con 7 a 15 dígitos.')

const emailPattern =
  /^[\p{L}\p{N}!#$%&'*+/=?^_\x60{|}~-]+(?:\.[\p{L}\p{N}!#$%&'*+/=?^_\x60{|}~-]+)*@[\p{L}\p{N}](?:[\p{L}\p{N}-]*[\p{L}\p{N}])?(?:\.[\p{L}\p{N}](?:[\p{L}\p{N}-]*[\p{L}\p{N}])?)+$/u
const email = patientText(254).refine(
  (value) => !value || (emailPattern.test(value) && value.indexOf('@') <= 64),
  'Ingresa un correo electrónico válido.',
)

export function validEcuadorianId(value: string) {
  if (!/^[0-9]{10}$/.test(value)) return false
  const prefix = Number(value.slice(0, 2))
  const third = Number(value[2])
  if (!(
    (prefix >= 1 && prefix <= 24 && third <= 5) ||
    (prefix === 30 && (third === 4 || third === 5))
  ))
    return false
  const sum = [...value.slice(0, 9)].reduce((total, character, index) => {
    const weighted = Number(character) * (index % 2 === 0 ? 2 : 1)
    return total + (weighted > 9 ? weighted - 9 : weighted)
  }, 0)
  return (10 - (sum % 10)) % 10 === Number(value[9])
}

const clinicDate = new Intl.DateTimeFormat('sv-SE', {
  timeZone: 'America/Guayaquil',
  year: 'numeric',
  month: '2-digit',
  day: '2-digit',
})

export function todayAtClinic() {
  const parts = Object.fromEntries(
    clinicDate.formatToParts().map(({ type, value }) => [type, value]),
  )
  return [parts.year, parts.month, parts.day].join('-')
}

export function patientAge(birthDate: string, today = todayAtClinic()) {
  const [year, month, day] = birthDate.split('-').map(Number)
  const [currentYear, currentMonth, currentDay] = today.split('-').map(Number)
  const leapYear = currentYear % 4 === 0 && (currentYear % 100 !== 0 || currentYear % 400 === 0)
  const birthday = month === 2 && day === 29 && !leapYear ? 28 : day
  return (
    currentYear -
    year -
    Number(currentMonth < month || (currentMonth === month && currentDay < birthday))
  )
}

const dateSchema = z.iso
  .date({ error: 'Ingresa una fecha de nacimiento válida.' })
  .refine(
    (date) => !date.startsWith('0000') && date <= todayAtClinic(),
    'La fecha debe ser válida y no puede estar en el futuro.',
  )

export const demographicsSchema = z
  .object({
    documentType: z.enum(documentTypes, { error: 'Selecciona el tipo de documento.' }),
    documentNumber: z
      .string()
      .transform((value) => trimPatientText(value).toUpperCase())
      .pipe(patientText(30, true)),
    firstName: patientText(100, true),
    lastName: patientText(100, true),
    birthDate: dateSchema,
    sex: z.enum(patientSexes, { error: 'Selecciona el sexo registrado.' }),
    email,
    phone,
    address: patientText(255),
    emergencyContactName: patientText(150),
    emergencyContactPhone: phone,
    guardianName: patientText(150),
    guardianPhone: phone,
  })
  .superRefine((values, ctx) => {
    if (values.documentType === 'NATIONAL_ID' && !validEcuadorianId(values.documentNumber)) {
      ctx.addIssue({
        code: 'custom',
        path: ['documentNumber'],
        message: 'Ingresa una cédula ecuatoriana válida de 10 dígitos.',
      })
    }
    if (dateSchema.safeParse(values.birthDate).success && patientAge(values.birthDate) < 18) {
      if (!values.guardianName)
        ctx.addIssue({
          code: 'custom',
          path: ['guardianName'],
          message: 'Ingresa el nombre del responsable del menor.',
        })
      if (!values.guardianPhone)
        ctx.addIssue({
          code: 'custom',
          path: ['guardianPhone'],
          message: 'Ingresa el teléfono del responsable del menor.',
        })
    }
  })

export type DemographicFields = z.infer<typeof demographicsSchema>

export function demographicFields(
  patient?: ClinicalPatient & { address?: string | null },
): DemographicFields {
  return {
    documentType: patient?.documentType ?? 'NATIONAL_ID',
    documentNumber: patient?.documentNumber ?? '',
    firstName: patient?.firstName ?? '',
    lastName: patient?.lastName ?? '',
    birthDate: patient?.birthDate ?? '',
    sex: patient?.sex ?? 'UNKNOWN',
    email: patient?.email ?? '',
    phone: patient?.phone ?? '',
    address: patient?.address ?? '',
    emergencyContactName: patient?.emergencyContactName ?? '',
    emergencyContactPhone: patient?.emergencyContactPhone ?? '',
    guardianName: patient?.guardianName ?? '',
    guardianPhone: patient?.guardianPhone ?? '',
  }
}

export function patientDemographics(values: DemographicFields): PatientDemographics {
  return {
    ...values,
    email: values.email || null,
    phone: values.phone || null,
    address: values.address || null,
    emergencyContactName: values.emergencyContactName || null,
    emergencyContactPhone: values.emergencyContactPhone || null,
    guardianName: values.guardianName || null,
    guardianPhone: values.guardianPhone || null,
  }
}
