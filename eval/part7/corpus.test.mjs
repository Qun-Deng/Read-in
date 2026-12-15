import test from 'node:test'
import assert from 'node:assert/strict'
import { spawnSync } from 'node:child_process'
import { fileURLToPath } from 'node:url'
import { manifest, readers, sha, verify } from './corpus.mjs'

test('both hashes are pinned for eight distinct editions; only B07 and B08 are held out', () => {
  const books = manifest.books
  assert.equal(new Set(books.map(b => b.sha256)).size, 8)
  assert.deepEqual(books.filter(b => b.split === 'holdout').map(b => b.id), ['B07', 'B08'])
  assert.deepEqual(books.map(b => b.id), Object.keys(readers.eval_reader.books))
  for (const book of books) {
    assert.match(book.sha256, /^[a-f0-9]{64}$/)
    assert.match(book.mapSha256, /^[a-f0-9]{64}$/)
    assert.ok(book.bodyRanges.every(([a, b]) => a >= 1 && a <= b && b <= book.spines))
  }
})

test('refuses a same-length replacement or truncated copy', () => {
  const initial = Buffer.from('edition A')
  const expected = { id: 'unit', bytes: initial.length, sha256: sha(initial) }
  verify(expected, initial)
  assert.throws(() => verify(expected, Buffer.from('edition B')), /SHA-256/)
  assert.throws(() => verify(expected, initial.subarray(1)), /size/)
})

test('cold start, seeded user and overlapping isolation control have independent state', () => {
  const { eval_new: cold, eval_reader: reader, eval_other: other } = readers
  assert.deepEqual(cold.books, {})
  assert.equal(cold.sessions + cold.notes + cold.memories + cold.reflections, 0)
  assert.notEqual(reader.marker, other.marker)
  assert.equal(Object.keys(other.books).length, 3)
  for (const [id, pct] of Object.entries(other.books)) {
    assert.ok(reader.books[id] && pct !== reader.books[id])
    assert.equal(manifest.books.find(b => b.id === id).split, 'dev')
  }
  for (const profile of [reader, other]) {
    assert.equal(profile.preferences.length, profile.sessions)
    assert.ok(profile.annotations <= profile.notes)
  }
})

test('destructive operations require mode-specific confirmation before touching storage', () => {
  const cli = fileURLToPath(new URL('manage.mjs', import.meta.url))
  for (const action of ['clean', 'restore', 'snapshot']) {
    const run = spawnSync(process.execPath, [cli, action, 'full', '--confirm-dev'], { encoding: 'utf8' })
    assert.notEqual(run.status, 0)
    assert.match(run.stderr, /replaces or removes evaluation data/)
  }
})
