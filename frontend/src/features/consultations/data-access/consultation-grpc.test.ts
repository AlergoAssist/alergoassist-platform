import { describe, expect, it, vi } from 'vitest'
import { consultationGrpc, type ClinicalFields } from './consultation-grpc'

const fields: ClinicalFields = {
  reason: '',
  symptoms: '',
  observations: '',
  diagnosis: '',
  treatment: '',
  recommendations: '',
}

const encoder = new TextEncoder()

function field(number: number, value: string) {
  const bytes = encoder.encode(value)
  return Uint8Array.from([number << 3 | 2, bytes.length, ...bytes])
}

function frame(flags: number, payload: Uint8Array) {
  return Uint8Array.from([flags, 0, 0, 0, payload.length, ...payload])
}

function responseWithTrailers(status: string, message = '') {
  const reply = Uint8Array.from([
    ...field(1, 'consultation-id'),
    ...field(2, 'appointment-id'),
    ...field(3, 'patient-id'),
    ...field(4, 'doctor-id'),
    ...field(5, 'DRAFT'),
  ])
  const trailer = encoder.encode(`grpc-status: ${status}\r\ngrpc-message: ${message}\r\n`)
  return new Response(Uint8Array.from([...frame(0, reply), ...frame(0x80, trailer)]), { status: 200 })
}

describe('consultation gRPC-Web client', () => {
  it('parses the data frame and successful grpc trailers', async () => {
    const send = vi.fn().mockResolvedValue(responseWithTrailers('0'))

    const result = await consultationGrpc(send).createDraft('appointment-id', fields)

    expect(result).toMatchObject({ id: 'consultation-id', status: 'DRAFT' })
    expect(send).toHaveBeenCalledWith(
      '/grpc/consultation/alergoassist.consultation.v1.ConsultationApi/CreateDraft',
      expect.any(Uint8Array),
      expect.anything(),
    )
  })

  it('raises the grpc status from trailers on an HTTP 200 response', async () => {
    const send = vi.fn().mockResolvedValue(responseWithTrailers('7', 'doctor%20not%20allowed'))

    await expect(consultationGrpc(send).createDraft('appointment-id', fields)).rejects.toMatchObject({
      code: 'PERMISSION_DENIED',
      message: 'doctor not allowed',
    })
  })
})
