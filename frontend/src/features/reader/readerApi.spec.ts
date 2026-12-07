import { expect, it, vi } from 'vitest'

import { http } from '@/shared/api/http'
import { getBookFile } from './readerApi'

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
