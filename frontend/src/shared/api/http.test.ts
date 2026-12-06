import { describe, expect, it } from 'vitest'

import { apiRequest, http } from './http'

describe('apiRequest', () => {
  it('unwraps Result data', async () => {
    http.defaults.adapter = async (config) => ({
      data: { code: 200, message: 'ok', data: { id: 7 } },
      status: 200,
      statusText: 'OK',
      headers: {},
      config,
    })

    await expect(apiRequest<{ id: number }>({ url: '/books' })).resolves.toEqual({ id: 7 })
  })

  it('throws a typed application error', async () => {
    http.defaults.adapter = async (config) => ({
      data: { code: 409, message: 'duplicate', data: null },
      status: 200,
      statusText: 'OK',
      headers: {},
      config,
    })

    await expect(apiRequest({ url: '/books' })).rejects.toMatchObject({
      code: 409,
      message: 'duplicate',
    })
  })
})
