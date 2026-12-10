import { expect, it, vi } from 'vitest'

import { http } from '@/shared/api/http'
import { getBookArrayBuffer, getBookFile } from './readerApi'

vi.mock('@/shared/api/http', () => ({
  apiRequest: vi.fn(),
  http: { get: vi.fn() },
}))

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
  vi.mocked(http.get).mockResolvedValue({ data: buffer })

  await expect(getBookArrayBuffer(7, controller.signal)).resolves.toBe(buffer)
  expect(http.get).toHaveBeenCalledWith('/books/7/file', {
    responseType: 'arraybuffer',
    timeout: 60_000,
    signal: controller.signal,
  })
})
