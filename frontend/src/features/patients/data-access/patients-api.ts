import { z } from 'zod'
import type { AuthenticatedRequest } from '../../auth/application/web-session'
import { uuidPattern } from '../../../shared/api/identifiers'

const patientsPath = '/api/v1/patients'
export const patientIdPattern = new RegExp('^' + uuidPattern + '$')
export const documentTypes = ['NATIONAL_ID', 'PASSPORT', 'OTHER'] as const
export const patientSexes = ['MALE', 'FEMALE', 'INTERSEX', 'UNKNOWN'] as const
export const patientStatuses = ['ACTIVE', 'INACTIVE'] as const

const id = z.string().regex(patientIdPattern)
const count = z.int().nonnegative()
const optionalText = z.string().nullish()
const basic = z.object({
  id,
  firstName: z.string(),
  lastName: z.string(),
  birthDate: z.iso.date(),
  sex: z.enum(patientSexes),
  status: z.enum(patientStatuses),
  doctorId: id.nullish(),
})
const clinical = basic.extend({
  documentType: z.enum(documentTypes),
  documentNumber: z.string(),
  email: optionalText,
  phone: optionalText,
  emergencyContactName: optionalText,
  emergencyContactPhone: optionalText,
  guardianName: optionalText,
  guardianPhone: optionalText,
})
const administrative = clinical.extend({
  address: optionalText,
  version: count,
  createdAt: z.iso.datetime(),
  updatedAt: z.iso.datetime(),
  createdBy: id,
  updatedBy: id,
})
// The server omits fields from projections the caller cannot read.
const patient = z.union([administrative, clinical, basic])
const assignment = z.object({
  id,
  doctorId: id,
  assignedAt: z.iso.datetime(),
  assignedBy: id,
  endedAt: z.iso.datetime().nullish(),
  endedBy: id.nullish(),
  assignmentReason: optionalText,
  endReason: optionalText,
  active: z.boolean(),
})
const page = <T extends z.ZodType>(item: T) =>
  z.object({
    content: z.array(item),
    page: count,
    size: z.int().positive(),
    totalElements: count,
  })
const patientPage = page(patient).extend({ totalPages: count })
const history = page(assignment).extend({ totalPages: count })
const doctorPage = page(z.object({ id, firstName: z.string(), lastName: z.string() }))

export type Patient = z.infer<typeof patient>
export type ClinicalPatient = z.infer<typeof clinical>
export type AdministrativePatient = z.infer<typeof administrative>
export type PatientStatus = Patient['status']
export type PatientDemographics = Pick<
  AdministrativePatient,
  'documentType' | 'documentNumber' | 'firstName' | 'lastName' | 'birthDate' | 'sex'
> &
  Record<
    | 'email'
    | 'phone'
    | 'address'
    | 'emergencyContactName'
    | 'emergencyContactPhone'
    | 'guardianName'
    | 'guardianPhone',
    string | null
  >
export const patientSorts = [
  'lastName,asc',
  'lastName,desc',
  'firstName,asc',
  'firstName,desc',
  'createdAt,desc',
  'createdAt,asc',
] as const
export type PatientFilters = {
  search: string
  status: PatientStatus | ''
  doctorId: string
  sort: (typeof patientSorts)[number]
  page: number
  size: number
}

const problems = new Map([
  ['A patient already uses this document.', 'duplicate'],
  ['Patient version is stale.', 'version'],
  ['Patient was modified concurrently.', 'version'],
  ['Patient assignment was modified concurrently.', 'version'],
  ['Patient must be active for assignment.', 'inactive'],
  ['A reason is required for reassignment.', 'reason'],
  ['Identity verification is temporarily unavailable.', 'identity'],
  ['Identity returned an invalid verification response.', 'identity'],
])

export class PatientRequestError extends Error {
  constructor(
    readonly status: number,
    readonly problem?: string,
  ) {
    super('Patient workspace request failed')
  }
}

async function read<T>(response: Response, schema: z.ZodType<T>, expected = 200): Promise<T> {
  if (response.status !== expected) {
    const body: unknown = await response.json().catch(() => null)
    const issue = z.object({ detail: z.string() }).safeParse(body)
    throw new PatientRequestError(
      response.status,
      issue.success ? problems.get(issue.data.detail) : undefined,
    )
  }

  const body: unknown = await response.json().catch(() => null)
  const result = schema.safeParse(body)
  if (!result.success) throw new PatientRequestError(0)
  return result.data
}

export function patientsApi(request: AuthenticatedRequest) {
  const detailPath = (id: string) => patientsPath + '/' + id
  return {
    list: async (
      { page, size, sort, search, status, doctorId }: PatientFilters,
      signal?: AbortSignal,
    ) => {
      const query = new URLSearchParams({ page: String(page), size: String(size), sort })
      if (search) query.set('search', search)
      if (status) query.set('status', status)
      if (doctorId) query.set('doctorId', doctorId)
      return read(await request(patientsPath + '?' + query, { signal }), patientPage)
    },
    detail: async (id: string, signal?: AbortSignal) =>
      read(await request(detailPath(id), { signal }), patient),
    create: async (json: PatientDemographics) =>
      read(await request(patientsPath, { method: 'POST', json }), administrative, 201),
    update: async (id: string, json: PatientDemographics & { version: number }) =>
      read(await request(detailPath(id), { method: 'PUT', json }), administrative),
    changeStatus: async (
      id: string,
      json: { status: PatientStatus; reason: string; version: number },
    ) => read(await request(detailPath(id) + '/status', { method: 'PATCH', json }), administrative),
    assign: async (
      id: string,
      json: { doctorId: string; reason: string | null; version: number },
    ) =>
      read(
        await request(detailPath(id) + '/assignment', { method: 'PUT', json }),
        z.object({ assignment, version: count }),
      ),
    history: async (id: string, page: number, size: number, signal?: AbortSignal) =>
      read(
        await request(
          detailPath(id) +
            '/assignments?' +
            new URLSearchParams({ page: String(page), size: String(size) }),
          { signal },
        ),
        history,
      ),
    doctors: async (page: number, size: number, signal?: AbortSignal) =>
      read(
        await request(
          '/api/v1/users/doctors?' +
            new URLSearchParams({ page: String(page), size: String(size) }),
          { signal },
        ),
        doctorPage,
      ),
  }
}
