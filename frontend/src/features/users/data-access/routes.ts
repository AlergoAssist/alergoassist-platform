import { uuidPattern } from '../../../shared/api/identifiers.ts'

export const userRoutes = [
  { path: /^\/api\/v1\/users$/, methods: ['GET', 'POST'] },
  { path: /^\/api\/v1\/users\/active-directory$/, methods: ['POST'] },
  { path: /^\/api\/v1\/users\/doctors$/, methods: ['GET'] },
  { path: new RegExp(`^/api/v1/users/${uuidPattern}$`), methods: ['GET', 'PUT'] },
  { path: new RegExp(`^/api/v1/users/${uuidPattern}/status$`), methods: ['PATCH'] },
  { path: new RegExp(`^/api/v1/users/${uuidPattern}/roles$`), methods: ['PUT'] },
  { path: new RegExp(`^/api/v1/roles(?:/${uuidPattern})?$`), methods: ['GET'] },
  { path: /^\/api\/v1\/permissions$/, methods: ['GET'] },
]
