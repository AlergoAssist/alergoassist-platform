import { uuidPattern } from '../../../shared/api/identifiers.ts'

const base = '/api/v1/appointments'

export const appointmentRoutes = [
  { path: new RegExp('^' + base + '$'), methods: ['GET', 'POST'] },
  { path: new RegExp('^' + base + '/(availability|patients)$'), methods: ['GET'] },
  { path: new RegExp('^' + base + '/' + uuidPattern + '$'), methods: ['GET', 'PUT'] },
  {
    path: new RegExp('^' + base + '/' + uuidPattern + '/(availability|history|patient)$'),
    methods: ['GET'],
  },
  { path: new RegExp('^' + base + '/' + uuidPattern + '/status$'), methods: ['PATCH'] },
  { path: new RegExp('^' + base + '/schedules/' + uuidPattern + '$'), methods: ['GET', 'PUT'] },
  {
    path: new RegExp('^' + base + '/schedules/' + uuidPattern + '/exceptions$'),
    methods: ['POST'],
  },
  {
    path: new RegExp('^' + base + '/schedules/' + uuidPattern + '/exceptions/' + uuidPattern + '$'),
    methods: ['PUT', 'DELETE'],
  },
]

export function isAppointmentReservation(method: string, path: string) {
  return method === 'POST' && path.split('?', 1)[0] === base
}
