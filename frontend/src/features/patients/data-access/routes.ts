import { uuidPattern } from '../../../shared/api/identifiers.ts'

export const patientRoutes = [
  { path: /^\/api\/v1\/patients$/, methods: ['GET', 'POST'] },
  { path: new RegExp(`^/api/v1/patients/${uuidPattern}$`), methods: ['GET', 'PUT'] },
  { path: new RegExp(`^/api/v1/patients/${uuidPattern}/status$`), methods: ['PATCH'] },
  { path: new RegExp(`^/api/v1/patients/${uuidPattern}/assignment$`), methods: ['PUT'] },
  { path: new RegExp(`^/api/v1/patients/${uuidPattern}/assignments$`), methods: ['GET'] },
]
