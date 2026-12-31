import { describe, expect, it } from 'vitest'
import { notificationDisplay } from './notification-display'

describe('notificationDisplay', () => {
  it('renders a reminder in Spanish with the scheduled Guayaquil date and patient name', () => {
    const result = notificationDisplay(
      {
        type: 'AppointmentReminder',
        title: 'Appointment reminder',
        body: 'Your appointment reminder is due.',
        reminder: { appointmentId: 'appointment-1', scheduledAt: '2026-01-02T13:00:00Z', slot: '24H' },
      },
      'Ana Pérez',
    )
    expect(result.title).toBe('Recordatorio de cita')
    expect(result.body).toContain('Ana Pérez')
    expect(result.body).toContain('2 de enero de 2026')
    expect(result.body).toContain('24 horas')
  })

  it('uses a neutral fallback and preserves ordinary notifications', () => {
    const reminder = notificationDisplay(
      {
        type: 'AppointmentReminder',
        title: 'Old title',
        body: 'Old body',
        reminder: { appointmentId: 'appointment-1', scheduledAt: '2026-01-02T13:00:00Z', slot: '1H' },
      },
    )
    expect(reminder.body).toContain('tu paciente')
    expect(reminder.body).toContain('1 hora')
    expect(notificationDisplay({ type: 'PatientAssigned', title: 'Assigned', body: 'Body' })).toEqual({
      title: 'Assigned',
      body: 'Body',
    })
  })

  it('shows the patient name only when the authorized lookup returned one', () => {
    expect(notificationDisplay({ type: 'PatientAssigned', title: 'Assigned', body: 'Body' }, 'Ana Pérez')).toEqual({
      title: 'Nueva asignación',
      body: 'Se te ha asignado el paciente Ana Pérez.',
    })
  })
})
