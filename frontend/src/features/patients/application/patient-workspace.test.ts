import { describe, expect, it, vi } from 'vitest'
import {
  demographicFields,
  demographicsSchema,
  patientAge,
  patientDemographics,
  validEcuadorianId,
} from './patient-forms'
import { patientAccess, patientError, requiresPatientRefresh } from './patient-workspace'
import { PatientRequestError, patientsApi } from '../data-access/patients-api'

const example = {
  ...demographicFields(),
  documentType: 'PASSPORT' as const,
  documentNumber: ' fixture-99 ',
  firstName: 'Example',
  lastName: 'Patient',
  birthDate: '1988-01-01',
}
const id = '00000000-0000-4000-8000-000000000001'

describe('patient rules', () => {
  it('requires an eligible province and digit checksum for an Ecuadorian ID', () => {
    expect(validEcuadorianId('3040000006')).toBe(true)
    expect(validEcuadorianId('3040000004')).toBe(false)
    expect(validEcuadorianId('0040000002')).toBe(false)
    expect(validEcuadorianId('30A0000003')).toBe(false)
  })

  it('matches the clinic calendar and leap-day birthday boundary', () => {
    expect(patientAge('2008-02-29', '2026-02-27')).toBe(17)
    expect(patientAge('2008-02-29', '2026-02-28')).toBe(18)
    expect(patientAge('2008-12-07', '2026-12-06')).toBe(17)
  })

  it('requires guardian name and phone for a minor and validates contact syntax', () => {
    const minor = { ...example, birthDate: '2020-01-01' }
    const fields = demographicsSchema.safeParse(minor)
    expect(fields.error?.issues.map((issue) => issue.path[0])).toEqual([
      'guardianName',
      'guardianPhone',
    ])
    expect(
      demographicsSchema.safeParse({
        ...minor,
        guardianName: 'Fictional Guardian',
        guardianPhone: '+593 (99) 000-0000',
      }).success,
    ).toBe(true)
    expect(demographicsSchema.safeParse({ ...example, phone: '000000a' }).success).toBe(false)
    expect(demographicsSchema.safeParse({ ...example, email: 'fixture@example' }).success).toBe(
      false,
    )
    expect(demographicsSchema.safeParse({ ...example, birthDate: '0000-12-06' }).success).toBe(
      false,
    )
  })

  it('normalizes documents and sends empty optional fields as null', () => {
    expect(patientDemographics(demographicsSchema.parse(example))).toMatchObject({
      documentNumber: 'FIXTURE-99',
      phone: null,
      email: null,
      guardianName: null,
    })
  })
})

describe('patient permissions and transport', () => {
  const permissions = [
    'PATIENT_READ',
    'PATIENT_CREATE',
    'PATIENT_UPDATE',
    'PATIENT_ASSIGN',
    'DOCTOR_VERIFY',
    'DOCTOR_LIST',
  ]

  it('requires the assistant role and each relevant effective permission', () => {
    for (const role of ['ADMIN', 'DOCTOR', 'NURSE']) {
      expect(patientAccess([role], permissions)).toMatchObject({
        administrative: false,
        create: false,
        update: false,
        assign: false,
      })
    }
    expect(patientAccess(['ASSISTANT'], permissions)).toEqual({
      administrative: true,
      create: true,
      update: true,
      doctors: true,
      assign: true,
    })
    expect(
      patientAccess(['ASSISTANT'], ['PATIENT_READ', 'PATIENT_ASSIGN', 'DOCTOR_LIST']).assign,
    ).toBe(false)
  })

  it('sends supported filters and preserves a basic projection', async () => {
    const basic = {
      id,
      firstName: 'Example',
      lastName: 'Patient',
      birthDate: '1988-01-01',
      sex: 'UNKNOWN',
      status: 'ACTIVE',
      doctorId: null,
    }
    const request = vi.fn(async () =>
      Response.json({
        content: [basic],
        page: 1,
        size: 10,
        totalElements: 11,
        totalPages: 2,
      }),
    )
    const data = await patientsApi(request).list({
      search: 'Example & Co',
      status: 'ACTIVE',
      doctorId: id,
      sort: 'lastName,asc',
      page: 1,
      size: 10,
    })
    expect(request.mock.calls).toEqual([
      [
        '/api/v1/patients?page=1&size=10&sort=lastName%2Casc&search=Example+%26+Co&status=ACTIVE&doctorId=' +
          id,
        { signal: undefined },
      ],
    ])
    expect(data.content[0]).toEqual(basic)
    expect(data.content[0]).not.toHaveProperty('documentNumber')
  })

  it('sends the current version to Patient and uses only the public Identity catalog', async () => {
    const request = vi.fn(async () =>
      Response.json({ content: [], page: 1, size: 20, totalElements: 20 }),
    )
    const api = patientsApi(request)
    await api.doctors(1, 20)
    await expect(api.assign(id, { doctorId: id, reason: null, version: 7 })).rejects.toBeInstanceOf(
      PatientRequestError,
    )
    expect(request.mock.calls).toEqual([
      ['/api/v1/users/doctors?page=1&size=20', { signal: undefined }],
      [
        '/api/v1/patients/' + id + '/assignment',
        { method: 'PUT', json: { doctorId: id, reason: null, version: 7 } },
      ],
    ])
  })

  it('distinguishes duplicate identification, stale versions and unavailable eligibility checks', async () => {
    const duplicate = await patientsApi(
      vi.fn(async () =>
        Response.json({ detail: 'A patient already uses this document.' }, { status: 409 }),
      ),
    )
      .create(patientDemographics(example))
      .catch((error: unknown) => error)
    expect(patientError(duplicate)).toContain('tipo y número')
    expect(requiresPatientRefresh(duplicate)).toBe(false)
    expect(requiresPatientRefresh(new PatientRequestError(409, 'version'))).toBe(true)
    expect(patientError(new PatientRequestError(422), 'assignment')).toContain(
      'ya no está habilitado',
    )
    expect(patientError(new PatientRequestError(503, 'identity'), 'assignment')).toContain(
      'Consulta el estado actual',
    )
  })
})
