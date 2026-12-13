import test from 'node:test'
import assert from 'node:assert/strict'
import { report } from './report.mjs'

function batch(arm = 'A') {
  const ids = ['entity-01', 'compat-02']
  return {
    header: { version: 1, ids, mode: 'live', arm, main: 'main', fingerprint: 'one', background: true },
    rows: ids.map(id => ({
      id, completed: true, accounted: true, expectedTask: 'LEGACY', context: { task: 'LEGACY' },
      checks: [], violations: [], elapsedMs: 100, firstTextMs: 50,
      events: [{ input: 10, output: 20, usd: 0.03 }, { input: 5, output: 3, usd: 0.02, phase: 'TITLE' }],
    })),
    reviews: ids.map((id, i) => ({ id, success: i === 0, citationsSupported: null, refusalCorrect: null })),
  }
}

test('uses all case costs, including unsuccessful tasks and background work', () => {
  const data = batch()
  data.rows[1].firstTextMs = 700
  const md = report([data])
  assert.match(md, /50\/700/)
  assert.match(md, /前台：2 次，\$0\.060000；后台：2 次，\$0\.040000/)
  assert.match(md, /\$0\.100000 \| \$0\.100000/)
  data.reviews[0].success = false
  assert.match(report([data]), /\$0\.100000 \| —/)
  data.reviews[0].success = true
  data.reviews[0].citationsSupported = false
  assert.match(report([data]), /\$0\.100000 \| —/)
})

test('distinguishes synchronous outline work from disabled background jobs', () => {
  const data = batch()
  data.header.background = false
  for (const row of data.rows) row.events[1].phase = 'DIGEST'
  const md = report([data])
  assert.match(md, /前台：4 次，\$0\.100000；后台：0 次/)
  assert.match(md, /DIGEST）：2 次，\$0\.040000/)
})

test('does not score missing reviews, incomplete usage, offline runs or boundary violations as success', () => {
  const data = batch()
  data.reviews[1].success = null
  assert.match(report([data]), /\$0\.100000 \| —/)
  data.reviews[1].success = false
  data.rows[0].violations.push('wrong-book')
  assert.match(report([data]), /\$0\.100000 \| —/)
  data.rows[1].events[0].usd = null
  assert.doesNotMatch(report([data]), /\$/)
  data.rows[1].events[0].usd = 0.03
  data.rows[0].accounted = false
  assert.doesNotMatch(report([data]), /\$/)
  data.rows[0].accounted = true
  data.header.mode = 'offline'
  assert.doesNotMatch(report([data]), /\$/)
})

test('rejects mismatched arms, incomplete batches and invalid reviews; names lost cases', () => {
  const b = batch('B')
  b.reviews[0].success = false
  assert.match(report([batch(), b]), /回退.*entity-01/)
  assert.throws(() => report([batch(), batch()]), /Duplicate/)
  b.header.fingerprint = 'two'
  assert.throws(() => report([batch(), b]), /fingerprint/)
  b.header.fingerprint = 'one'
  b.reviews[0].success = 'false'
  assert.throws(() => report([b]), /Invalid review/)
  b.rows.pop()
  assert.throws(() => report([batch(), b]), /Incomplete/)
})
