import { describe, expect, it } from 'vitest'

import { MAX_EPUB_BYTES, validateEpubFile } from './book-file'

function fakeFile(name: string, size: number): File {
  return { name, size } as File
}

describe('EPUB file validation', () => {
  it('accepts an EPUB at the size limit', () => {
    expect(validateEpubFile(fakeFile('book.EPUB', MAX_EPUB_BYTES))).toBeNull()
  })

  it('rejects other extensions, empty files and oversized files', () => {
    expect(validateEpubFile(fakeFile('book.pdf', 100))).toContain('EPUB')
    expect(validateEpubFile(fakeFile('book.epub', 0))).toContain('为空')
    expect(validateEpubFile(fakeFile('book.epub', MAX_EPUB_BYTES + 1))).toContain('20MB')
  })
})
