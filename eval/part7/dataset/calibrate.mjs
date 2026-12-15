import { readFileSync } from 'node:fs'
import { join } from 'node:path'
import assert from 'node:assert/strict'
import { home, sha } from '../corpus.mjs'
import { rubric, semantics } from './score.mjs'

const batch = process.argv[2]
assert.ok(/^[\w-]+$/.test(batch ?? ''))
const dir = join(home, 'calibration', batch)
function records(name) {
  const lines = readFileSync(join(dir, name + '.jsonl'), 'utf8').trim().split(/\r?\n/).map(line => JSON.parse(line))
  const map = new Map(lines.map(r => [r.id, r]))
  assert.equal(lines.length, map.size)
  return map
}
const items = records('blind')
const key = records('key')
const judge = records('session.judge')
const human = records('human')
for (const group of [key, judge, human]) assert.equal(group.size, items.size)
const counts = () => ({ PASS: 0, FAIL: 0, REVIEW: 0, NA: 0, seen: 0,
  paired: 0, humanPass: 0, humanFail: 0, falsePass: 0, falseFail: 0 })
const result = { pilot: counts(), reserved: counts() }
const queue = []
for (const [id, sample] of items) {
  const k = key.get(id)
  assert.equal(sha(JSON.stringify(sample)), k.sampleHash, 'Review input drift')
  const row = judge.get(id)
  assert.equal(row.sampleHash, k.sampleHash, 'Judge sample mismatch')
  assert.equal(row.rubric, rubric.version)
  assert.equal(row.requestedJudge, rubric.requestedJudge)
  assert.ok(['yes', 'no', 'na', 'unsure'].includes(row.citations) && row.reason.trim())
  const stats = result[k.phase]
  let verdict = row.profile === 'na' ? 'NA' : semantics(row.profile, row.marks).verdict
  if (row.citations === 'no' || row.behaviorMatches === false) verdict = 'FAIL'
  if (verdict === 'PASS' && (row.citations === 'unsure' || row.behaviorMatches !== true
      || row.possibleSpoiler !== false)) verdict = 'REVIEW'
  if (row.previouslySeen) stats.seen++
  else stats[verdict]++
  const reference = human.get(id).verdict
  assert.ok([null, 'PASS', 'FAIL', 'REVIEW', 'NA'].includes(reference))
  if (!row.previouslySeen && ['PASS', 'FAIL'].includes(reference) && ['PASS', 'FAIL'].includes(verdict)) {
    stats.paired++
    stats[reference === 'PASS' ? 'humanPass' : 'humanFail']++
    if (reference !== verdict) stats[reference === 'FAIL' ? 'falsePass' : 'falseFail']++
  }
  if (verdict === 'REVIEW' || verdict === 'FAIL' || row.previouslySeen) queue.push(id)
}
for (const stats of Object.values(result)) {
  stats.falsePassRate = stats.humanFail ? stats.falsePass / stats.humanFail : null
  stats.falseFailRate = stats.humanPass ? stats.falseFail / stats.humanPass : null
}
console.log(JSON.stringify({ semanticScreenOnly: true, result, priorityReview: queue }, null, 2))
