export type ReminderContext = {
  appointmentId: string
  scheduledAt: string
  slot: '24H' | '1H'
}

export type NotificationDisplayInput = {
  type: string
  title: string
  body: string
  reminder?: ReminderContext | null
}

export function notificationDisplay(item: NotificationDisplayInput, patientName?: string) {
  if (item.type === 'PatientAssigned') {
    const subject = patientName?.trim()
    return subject
      ? { title: 'Nueva asignación', body: `Se te ha asignado el paciente ${subject}.` }
      : { title: item.title, body: item.body }
  }
  if (item.type !== 'AppointmentReminder' || !item.reminder) {
    return { title: item.title, body: item.body }
  }
  const scheduled = new Intl.DateTimeFormat('es-EC', {
    dateStyle: 'full',
    timeStyle: 'short',
    timeZone: 'America/Guayaquil',
  }).format(new Date(item.reminder.scheduledAt))
  const slot = item.reminder.slot === '24H' ? '24 horas' : '1 hora'
  const subject = patientName?.trim() || 'tu paciente'
  return {
    title: 'Recordatorio de cita',
    body: `Cita con ${subject}: ${scheduled}. Recordatorio de ${slot}.`,
  }
}
