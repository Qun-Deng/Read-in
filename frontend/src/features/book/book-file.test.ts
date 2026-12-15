import { describe, expect, it } from 'vitest'

import { validateEpubFile } from './book-file'

function fakeFile(name: string, size: number): File {
  return { name, size } as File
}

describe('EPUB file validation', () => {
  it('leaves the configurable size policy to the server', () => {
    expect(validateEpubFile(fakeFile('book.EPUB', 45_341_575))).toBeNull()
  })

  it('rejects other extensions and empty files', () => {
    expect(validateEpubFile(fakeFile('book.pdf', 100))).toContain('EPUB')
    expect(validateEpubFile(fakeFile('book.epub', 0))).toContain('为空')
  })
})
