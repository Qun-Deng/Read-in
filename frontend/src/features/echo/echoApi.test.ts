import { describe, expect, it, vi } from 'vitest'

import { apiRequest } from '@/shared/api/http'
import {
  ignoreEcho,
  listEchoes,
  readerLocation,
  saveEcho,
  type EchoEvidence,
} from './echoApi'

vi.mock('@/shared/api/http', () => ({ apiRequest: vi.fn() }))

describe('echo API', () => {
  it('lists, saves, and ignores echoes through the backend contract', async () => {
    await listEchoes({ status: 'PENDING', bookId: 7 })
    expect(apiRequest).toHaveBeenLastCalledWith({
      method: 'GET',
      url: '/echoes',
      params: { status: 'PENDING', bookId: 7 },
    })

    await saveEcho(11)
    expect(apiRequest).toHaveBeenLastCalledWith({
      method: 'POST',
      url: '/echoes/11/save',
    })

    await ignoreEcho(11)
    expect(apiRequest).toHaveBeenLastCalledWith({
      method: 'POST',
      url: '/echoes/11/ignore',
    })
  })

  it('prefers a CFI and falls back to the source spine for chunk evidence', () => {
    const noteEvidence: EchoEvidence = {
      noteId: 8,
      chunkId: null,
      bookId: 3,
      bookTitle: 'A Book',
      cfiRange: 'epubcfi(/6/4)',
      chapterTitle: 'Chapter',
      spineIndex: null,
      quoteText: 'Quote',
      content: null,
    }
    expect(readerLocation(noteEvidence)).toEqual({
      name: 'reader',
      params: { bookId: 3 },
      query: { cfi: 'epubcfi(/6/4)' },
    })

    expect(readerLocation({
      ...noteEvidence,
      noteId: null,
      chunkId: 12,
      cfiRange: null,
      spineIndex: 2,
    })).toEqual({
      name: 'reader',
      params: { bookId: 3 },
      query: { spine: '2' },
    })
  })
})
