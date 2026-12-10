import { beforeEach, expect, it, vi } from 'vitest'

import { http } from '@/shared/api/http'
import { loadCachedBookFile, saveCachedBookFile } from './engine/bookFileCache'
import { getBookArrayBuffer, getBookFile, prefetchBookFile } from './readerApi'

vi.mock('@/shared/api/http', () => ({
  apiRequest: vi.fn(),
  http: { get: vi.fn() },
}))

vi.mock('./engine/bookFileCache', () => ({
  loadCachedBookFile: vi.fn(),
  saveCachedBookFile: vi.fn(),
}))

beforeEach(() => {
  vi.resetAllMocks()
  vi.mocked(loadCachedBookFile).mockResolvedValue(null)
  vi.mocked(saveCachedBookFile).mockResolvedValue(undefined)
})

it('loads the owned EPUB through the authenticated same-origin file endpoint', async () => {
  const blob = new Blob(['epub'])
  vi.mocked(http.get).mockResolvedValue({ data: blob })

  await expect(getBookFile(7)).resolves.toBe(blob)
  expect(http.get).toHaveBeenCalledWith('/books/7/file', {
    responseType: 'blob',
    timeout: 120_000,
  })
})

it('loads the owned EPUB as an ArrayBuffer with abort support', async () => {
  const buffer = new ArrayBuffer(8)
  const controller = new AbortController()
  vi.mocked(http.get).mockResolvedValue({ data: buffer, status: 200, headers: { etag: '"abc"' } })

  await expect(getBookArrayBuffer(7, controller.signal)).resolves.toBe(buffer)
  expect(http.get).toHaveBeenCalledWith('/books/7/file', {
    responseType: 'arraybuffer',
    timeout: 60_000,
    signal: controller.signal,
  })
})

it('returns cached EPUB bytes immediately without hitting the network', async () => {
  const cachedBuffer = new Uint8Array([80, 75, 3, 4]).buffer
  vi.mocked(loadCachedBookFile).mockResolvedValue({
    bookId: 9,
    fileSize: 4,
    etag: '"v1"',
    buffer: cachedBuffer,
    savedAt: Date.now(),
  })

  const result = await getBookArrayBuffer(9, undefined, { expectedFileSize: 4 })
  expect(result.byteLength).toBe(4)
  expect(http.get).not.toHaveBeenCalled()
})

it('shares an in-flight prefetch request when entering the reader immediately', async () => {
  const buffer = new Uint8Array([80, 75, 3, 4, 5, 6]).buffer
  let resolveHttp!: (value: unknown) => void
  vi.mocked(http.get).mockReturnValue(new Promise((resolve) => { resolveHttp = resolve }) as never)

  prefetchBookFile(12, 6)
  const pending = getBookArrayBuffer(12)
  resolveHttp({ data: buffer, status: 200, headers: {} })

  const result = await pending
  expect(result.byteLength).toBe(6)
  expect(http.get).toHaveBeenCalledTimes(1)
})
