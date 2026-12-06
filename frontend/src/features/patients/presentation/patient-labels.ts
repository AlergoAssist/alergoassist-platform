export const statusLabels = { ACTIVE: 'Activo', INACTIVE: 'Inactivo' }
export const documentLabels = {
  NATIONAL_ID: 'Cédula ecuatoriana',
  PASSPORT: 'Pasaporte',
  OTHER: 'Otro',
}
export const sexLabels = {
  MALE: 'Masculino',
  FEMALE: 'Femenino',
  INTERSEX: 'Intersexual',
  UNKNOWN: 'Sin especificar',
}

const date = new Intl.DateTimeFormat('es-EC', { dateStyle: 'medium', timeZone: 'UTC' })
const dateTime = new Intl.DateTimeFormat('es-EC', {
  dateStyle: 'medium',
  timeStyle: 'short',
  timeZone: 'America/Guayaquil',
})

export const calendarDate = (value: string) => date.format(new Date(value + 'T00:00:00Z'))
export const clinicDateTime = (value: string) => dateTime.format(new Date(value))
