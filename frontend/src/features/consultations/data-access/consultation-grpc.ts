import type { AuthenticatedGrpcRequest } from '../../auth/application/session'

export type ClinicalFields = {
  reason: string
  symptoms: string
  observations: string
  diagnosis: string
  treatment: string
  recommendations: string
}

export type Consultation = {
  id: string
  appointmentId: string
  patientId: string
  doctorId: string
  status: 'DRAFT' | 'COMPLETED'
  fields: ClinicalFields
  startedAt: string
  completedAt: string
  createdAt: string
  updatedAt: string
  version: number
}

export class ConsultationGrpcError extends Error {
  constructor(readonly code: string, message = 'Consultation request failed') {
    super(message)
  }
}

const service = '/grpc/consultation/alergoassist.consultation.v1.ConsultationApi/'
const encoder = new TextEncoder()
const decoder = new TextDecoder()

function concat(...values: Uint8Array[]) {
  const result = new Uint8Array(values.reduce((total, value) => total + value.length, 0))
  let offset = 0
  for (const value of values) {
    result.set(value, offset)
    offset += value.length
  }
  return result
}

function varint(value: number | bigint) {
  let current = BigInt(value)
  const bytes: number[] = []
  do {
    bytes.push(Number(current & 0x7fn) | (current > 0x7fn ? 0x80 : 0))
    current >>= 7n
  } while (current)
  return Uint8Array.from(bytes)
}

function stringField(field: number, value: string) {
  if (!value) return new Uint8Array()
  const bytes = encoder.encode(value)
  return concat(varint((field << 3) | 2), varint(bytes.length), bytes)
}

function message(fields: ClinicalFields) {
  return concat(
    stringField(1, fields.reason),
    stringField(2, fields.symptoms),
    stringField(3, fields.observations),
    stringField(4, fields.diagnosis),
    stringField(5, fields.treatment),
    stringField(6, fields.recommendations),
  )
}

function request(appointmentId: string, fields: ClinicalFields) {
  const nested = message(fields)
  return concat(stringField(1, appointmentId), varint(18), varint(nested.length), nested)
}

function identifierRequest(id: string) {
  return stringField(1, id)
}

function versionedRequest(id: string, version: number, fields: ClinicalFields) {
  const nested = message(fields)
  return concat(stringField(1, id), varint(16), varint(version), varint(26), varint(nested.length), nested)
}

type Field = { number: number; wire: number; value: Uint8Array | bigint }

function readVarint(bytes: Uint8Array, offset: number) {
  let value = 0n
  let shift = 0n
  while (offset < bytes.length) {
    const current = bytes[offset++]
    value |= BigInt(current & 0x7f) << shift
    if ((current & 0x80) === 0) return { value, offset }
    shift += 7n
  }
  throw new ConsultationGrpcError('INVALID_ARGUMENT')
}

function fields(bytes: Uint8Array) {
  const result: Field[] = []
  let offset = 0
  while (offset < bytes.length) {
    const tag = readVarint(bytes, offset)
    offset = tag.offset
    const number = Number(tag.value >> 3n)
    const wire = Number(tag.value & 7n)
    if (wire === 2) {
      const length = readVarint(bytes, offset)
      offset = length.offset
      const end = offset + Number(length.value)
      result.push({ number, wire, value: bytes.slice(offset, end) })
      offset = end
    } else if (wire === 0) {
      const value = readVarint(bytes, offset)
      result.push({ number, wire, value: value.value })
      offset = value.offset
    } else {
      throw new ConsultationGrpcError('INVALID_ARGUMENT')
    }
  }
  return result
}

function text(value: Field | undefined) {
  return value?.value instanceof Uint8Array ? decoder.decode(value.value) : ''
}

function clinical(value: Field | undefined): ClinicalFields {
  const nested = value?.value instanceof Uint8Array ? fields(value.value) : []
  return {
    reason: text(nested.find((item) => item.number === 1)),
    symptoms: text(nested.find((item) => item.number === 2)),
    observations: text(nested.find((item) => item.number === 3)),
    diagnosis: text(nested.find((item) => item.number === 4)),
    treatment: text(nested.find((item) => item.number === 5)),
    recommendations: text(nested.find((item) => item.number === 6)),
  }
}

function parseReply(bytes: Uint8Array): Consultation {
  const value = fields(bytes)
  const status = text(value.find((item) => item.number === 5))
  if (status !== 'DRAFT' && status !== 'COMPLETED') throw new ConsultationGrpcError('INVALID_ARGUMENT')
  return {
    id: text(value.find((item) => item.number === 1)),
    appointmentId: text(value.find((item) => item.number === 2)),
    patientId: text(value.find((item) => item.number === 3)),
    doctorId: text(value.find((item) => item.number === 4)),
    status,
    fields: clinical(value.find((item) => item.number === 6)),
    startedAt: text(value.find((item) => item.number === 7)),
    completedAt: text(value.find((item) => item.number === 8)),
    createdAt: text(value.find((item) => item.number === 9)),
    updatedAt: text(value.find((item) => item.number === 10)),
    version: Number(value.find((item) => item.number === 11)?.value ?? 0n),
  }
}

function parseTrailers(bytes: Uint8Array) {
  const headers = new Map<string, string>()
  for (const line of decoder.decode(bytes).split(/\r?\n/u)) {
    const separator = line.indexOf(':')
    if (separator <= 0) continue
    headers.set(line.slice(0, separator).trim().toLowerCase(), line.slice(separator + 1).trim())
  }
  return headers
}

const grpcCodes = [
  'OK',
  'CANCELLED',
  'UNKNOWN',
  'INVALID_ARGUMENT',
  'DEADLINE_EXCEEDED',
  'NOT_FOUND',
  'ALREADY_EXISTS',
  'PERMISSION_DENIED',
  'RESOURCE_EXHAUSTED',
  'FAILED_PRECONDITION',
  'ABORTED',
  'OUT_OF_RANGE',
  'UNIMPLEMENTED',
  'INTERNAL',
  'UNAVAILABLE',
  'DATA_LOSS',
  'UNAUTHENTICATED',
] as const

function grpcCode(value: string | null) {
  if (!value) return undefined
  const numeric = Number(value)
  return Number.isInteger(numeric) && numeric >= 0 && numeric < grpcCodes.length ? grpcCodes[numeric] : value
}

function parseFrames(bytes: Uint8Array) {
  const data: Uint8Array[] = []
  const trailers = new Map<string, string>()
  let offset = 0
  while (offset < bytes.length) {
    if (bytes.length - offset < 5) throw new ConsultationGrpcError('INTERNAL')
    const flags = bytes[offset]
    const length = new DataView(bytes.buffer, bytes.byteOffset + offset + 1, 4).getUint32(0)
    offset += 5
    const end = offset + length
    if (end > bytes.length) throw new ConsultationGrpcError('INTERNAL')
    const payload = bytes.slice(offset, end)
    if ((flags & 0x80) !== 0) {
      for (const [key, value] of parseTrailers(payload)) trailers.set(key, value)
    } else {
      data.push(payload)
    }
    offset = end
  }
  return { data: concat(...data), trailers }
}

async function call(send: AuthenticatedGrpcRequest, method: string, payload: Uint8Array, signal?: AbortSignal) {
  const header = new Uint8Array(5)
  header[0] = 0
  new DataView(header.buffer).setUint32(1, payload.length)
  const framed = concat(header, payload)
  const response = await send(service + method, framed, { signal })
  const bytes = new Uint8Array(await response.arrayBuffer())
  const parsed = bytes.length ? parseFrames(bytes) : { data: new Uint8Array(), trailers: new Map<string, string>() }
  const code = grpcCode(parsed.trailers.get('grpc-status') ?? response.headers.get('grpc-status'))
  const message = parsed.trailers.get('grpc-message') ?? response.headers.get('grpc-message')
  if (!response.ok || (code !== undefined && code !== 'OK')) {
    throw new ConsultationGrpcError(code ?? String(response.status), message ? decodeURIComponent(message) : undefined)
  }
  if (!parsed.data.length) throw new ConsultationGrpcError('UNAVAILABLE')
  return parseReply(parsed.data)
}

export function consultationGrpc(send: AuthenticatedGrpcRequest) {
  return {
    createDraft: (appointmentId: string, fields: ClinicalFields, signal?: AbortSignal) =>
      call(send, 'CreateDraft', request(appointmentId, fields), signal),
    get: (id: string, signal?: AbortSignal) => call(send, 'Get', identifierRequest(id), signal),
    updateDraft: (id: string, version: number, fields: ClinicalFields, signal?: AbortSignal) =>
      call(send, 'UpdateDraft', versionedRequest(id, version, fields), signal),
    complete: (id: string, version: number, fields: ClinicalFields, signal?: AbortSignal) =>
      call(send, 'Complete', versionedRequest(id, version, fields), signal),
  }
}
