// Build an offline review packet from a matched pair of existing, synthetic-corpus live runs.
// Keep the answer key separate. Never read or modify official *.review.json files.
import { randomBytes } from 'node:crypto'
import { mkdirSync, writeFileSync, readFileSync } from 'node:fs'
import { join } from 'node:path'
import assert from 'node:assert/strict'
import { home, sha } from '../corpus.mjs'

const [left, right, batch] = process.argv.slice(2)
assert.ok(/^[\w-]+$/.test(batch ?? ''), 'Usage: node blind.mjs live-A.jsonl live-B.jsonl BATCH')
const cases = readFileSync(new URL('../../agent/cases.jsonl', import.meta.url), 'utf8')
  .trim().split(/\r?\n/).map(line => JSON.parse(line))
const dir = join(home, 'calibration', batch)
const salt = randomBytes(32).toString('hex')
const key = [], packet = []
const groups = new Map()
for (const prefix of new Set(cases.map(c => c.id.split('-')[0]))) {
  const ids = cases.filter(c => c.id.startsWith(prefix + '-')).map(c => c.id)
  ids.sort((a,b) => sha(salt+a).localeCompare(sha(salt+b)))
  ids.forEach((id, i) => groups.set(id, i < ids.length / 2 ? 'pilot' : 'reserved'))
}
const runs = [left, right].map(file => {
  const input = readFileSync(file)
  const [header,...rows] = input.toString().trim().split(/\r?\n/).map(JSON.parse)
  assert.equal(header.mode, 'live')
  assert.deepEqual(rows.map(r => r.id).sort(), cases.map(c => c.id).sort())
  const hash = sha(input)
  for (const r of rows) {
    const sample = cases.find(c => c.id === r.id)
    assert.equal(sample.question, r.question)
    assert.equal(sample.level, r.scope)
    assert.ok(r.completed && r.answer.trim() && !r.violations.length, 'Not a clean live response: ' + r.id)
    const id = sha(salt + hash + r.id).slice(0, 12)
    const item = { id, scope: r.scope, question: r.question, selection: r.selection,
      citations: r.citations.map(({ label, type, bookTitle, chapterTitle, spineIndex, excerpt }) =>
        ({ label, type, bookTitle, chapterTitle, spineIndex, excerpt })),
      answer: r.answer }
    const sampleHash = sha(JSON.stringify(item))
    packet.push(item)
    key.push({ id, arm: header.arm, caseId: r.id, phase: groups.get(r.id), hash, sampleHash })
  }
  return header
})
assert.equal(runs[0].fingerprint, runs[1].fingerprint)
assert.notEqual(runs[0].arm, runs[1].arm)
mkdirSync(dir, { recursive: true, mode: 0o700 })
const save = (name, data) => writeFileSync(join(dir, name), data.map(x => JSON.stringify(x)).join('\n') + '\n',
  { flag: 'wx', mode: 0o600 })
packet.sort((a, b) => a.id.localeCompare(b.id))
save('blind.jsonl', packet)
save('key.jsonl', key)
save('human.jsonl', packet.map(({id}) => ({ id, verdict: null, reason: null })))
save('judge-input.jsonl', packet.map(item => ({ ...item, sampleHash: sha(JSON.stringify(item)) })))
console.log('Local matched live responses:', packet.length, 'in', dir)
