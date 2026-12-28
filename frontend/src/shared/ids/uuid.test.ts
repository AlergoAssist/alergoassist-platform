import { afterEach, describe, expect, it, vi } from 'vitest'
import { createUuid } from './uuid'

afterEach(() => vi.unstubAllGlobals())

describe('createUuid', () => {
  it('uses the native randomUUID when available', () => {
    vi.stubGlobal('crypto', { randomUUID: () => 'native-uuid' })
    expect(createUuid()).toBe('native-uuid')
  })

  it('uses cryptographic random values when randomUUID is unavailable', () => {
    vi.stubGlobal('crypto', {
      getRandomValues: (bytes: Uint8Array) => {
        bytes.fill(0xab)
        return bytes
      },
    })
    expect(createUuid()).toBe('abababab-abab-4bab-abab-abababababab')
  })

  it('fails closed when no cryptographic generator is available', () => {
    vi.stubGlobal('crypto', {})
    expect(() => createUuid()).toThrow('secure UUID generator')
  })
})
