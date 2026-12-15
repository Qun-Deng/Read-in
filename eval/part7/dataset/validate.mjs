import assert from 'node:assert/strict'
import { readFileSync } from 'node:fs'
import { execFileSync } from 'node:child_process'
import { fileURLToPath } from 'node:url'
import { join, resolve } from 'node:path'
import { home, manifest, readers, sha } from '../corpus.mjs'
import { rubric } from './score.mjs'

const root = fileURLToPath(new URL('.', import.meta.url))
const read = file => readFileSync(file, 'utf8').replaceAll('\r\n', '\n')
export const release = JSON.parse(read(join(root, 'release.json')))
const workflows = JSON.parse(read(join(root, 'workflows.json')))
const books = new Map(manifest.books.map(b => [b.id, b]))

export function loadLane(lane) {
  assert.ok(['dev', 'holdout'].includes(lane))
  const dir = lane === 'dev' ? root : join(home, 'full', 'part74')
  function lines(name) {
    const source = read(join(dir, name))
    assert.equal(sha(source), release.files[lane][name], lane + '/' + name + ' drift')
    return source.trimEnd().split('\n').map(line => JSON.parse(line))
  }
  return { cases: lines('cases.jsonl'), refs: lines('evidence.jsonl') }
}

// Match by edition, not by auto-increment IDs. Read the annotated slices only.
function passages(refs, mode) {
  const wanted = refs.map(r => {
    assert.ok(Number.isInteger(r.chunk) && /^[a-f0-9]{64}$/.test(books.get(r.book).sha256))
    return "('" + books.get(r.book).sha256 + "'," + r.chunk + ")"
  })
  const sql = "BEGIN READ ONLY;\n" + [
    'WITH wanted(hash, idx) AS (VALUES ' + wanted.join(',') + ')',
    "SELECT json_build_array(b.file_hash,c.chunk_index,c.anchor_json->>'spineIndex',c.content)",
    'FROM wanted w JOIN books b ON b.file_hash=w.hash JOIN users u ON u.id=b.user_id',
    'JOIN book_chunks c ON c.user_id=u.id AND c.book_id=b.id AND c.chunk_index=w.idx',
    "WHERE u.username='eval_reader' AND c.section_role='BODY';",
    'ROLLBACK;',
  ].join('\n')
  const out = execFileSync('docker', ['exec', '-i', 'readin-eval-' + mode + '-postgres-1',
    'psql', '-XqAt', '-v', 'ON_ERROR_STOP=1', '-U', 'eval_owner', '-d', 'readin_eval_' + mode],
  { input: sql, encoding: 'utf8' })
  const rows = out.trim().split('\n').map(line => JSON.parse(line))
  assert.equal(rows.length, refs.length)
  return new Map(refs.map(ref => {
    const row = rows.find(([hash, n]) => hash === books.get(ref.book).sha256 && n === ref.chunk)
    assert.ok(row && Number(row[2]) === ref.spine && sha(row[3]) === ref.sha256 && row[3].length === ref.chars,
      'Passage drift ' + ref.id)
    return [ref.id, row[3]]
  }))
}

export function validateCase(c, evidence, text) {
  const { id, input, expect: goal, setup = {} } = c
  const family = id.split('-')[0]
  assert.ok(/^[a-z]+-\d\d$/.test(id) && release.counts[family], id)
  const reader = readers[c.account]
  assert.ok(reader && input.question.trim() && goal.required.every(f => f.trim()) && goal.required.length, id)
  assert.ok(Array.isArray(goal.forbidden) && rubric.profiles[goal.rubric], id)
  assert.ok(['RETRIEVE', 'ANSWER', 'CANDIDATE', 'CLARIFY', 'ABSTAIN', 'PARTIAL', 'STATS',
    'DENY', 'PROPOSE', 'COMPARE', 'RECALL', 'WORKFLOW'].includes(goal.type), id)
  const expectedProfile = ['RETRIEVE', 'STATS', 'WORKFLOW'].includes(goal.type) ? 'rules'
    : ['CLARIFY', 'ABSTAIN', 'DENY'].includes(goal.type) ? 'restraint' : 'answer'
  assert.equal(goal.rubric, expectedProfile, id)
  assert.equal(new Set(goal.evidence).size, goal.evidence.length, id)
  assert.ok(['pilot', 'dev', 'holdout'].includes(c.phase), id)
  assert.ok(['LIBRARY', 'WHOLE_BOOK', 'CHAPTER', 'READ_SO_FAR', 'SELECTION'].includes(c.scope), id)
  assert.ok(['required', 'not-required', 'selection-or-citation'].includes(goal.citation), id)
  assert.ok(c.books.every(b => books.has(b) && (family === 'permission' || reader.books[b])), id)
  assert.equal(c.books.some(b => books.get(b).split === 'holdout'), c.phase === 'holdout', id)
  if (c.scope !== 'LIBRARY') assert.equal(c.books.length, 1, id)
  if (family === 'retrieval') assert.ok(goal.type === 'RETRIEVE' && goal.evidence.length, id)
  if (goal.rubric === 'answer' && goal.evidence.length) {
    assert.equal(goal.citation, c.scope === 'SELECTION' ? 'selection-or-citation' : 'required', id)
  }
  if (goal.type === 'WORKFLOW') assert.ok(workflows[setup.workflow]?.steps.length, id)
  if (goal.type === 'COMPARE') assert.equal(new Set(goal.evidence.map(k => evidence.get(k).book)).size, 2, id)
  if (goal.type === 'RECALL') assert.ok(reader.preferences[setup.preference - 1], id)
  if (family === 'spoiler') assert.ok(c.pair && c.position.ref && goal.checks.includes('visibleOnly'), id)
  if (goal.rubric === 'answer') assert.ok(goal.evidence.length || setup.source || setup.preference, id)
  if (goal.type === 'ABSTAIN') assert.equal(goal.evidence.length, 0, id)
  if (c.scope === 'SELECTION') assert.ok(input.selection && goal.evidence.length, id)
  const cursor = evidence.get(c.position?.ref)
  if (!['LIBRARY', 'WHOLE_BOOK'].includes(c.scope) && family !== 'permission') {
    assert.ok(c.position === 'profile' || cursor, id)
  }
  if (c.position?.ref) {
    assert.ok(cursor && c.books.includes(cursor.book) && Number.isInteger(c.position.visibleChars)
      && c.position.visibleChars > 0 && c.position.visibleChars <= cursor.chars, id)
  }
  for (const key of goal.evidence) {
    const ref = evidence.get(key)
    assert.ok(ref && c.books.includes(ref.book), id + ': foreign evidence')
    if (cursor) {
      assert.ok(ref.chunk <= cursor.chunk, id + ': future evidence')
      if (c.scope === 'CHAPTER') assert.equal(ref.spine, cursor.spine, id)
    }
    if (text && c.position === 'profile') {
      const map = JSON.parse(readFileSync(join(home, ref.book + '.json')))
      assert.ok(ref.spine <= map.positions[c.account].spine, id + ': future spine')
    }
  }
  if (text && cursor) {
    const allowed = text.get(cursor.id).slice(0, c.position.visibleChars)
    if (input.selection) assert.ok(allowed.includes(input.selection), id + ': selection unavailable')
    if (goal.visibleProof) assert.ok(allowed.includes(goal.visibleProof), id + ': partial proof unavailable')
  }
}

export function validate({ full = false, liveDb = false } = {}) {
  assert.equal(manifest.version, release.corpus)
  assert.equal(rubric.version, release.rubric)
  for (const [file, hash] of Object.entries(release.contracts)) {
    assert.equal(sha(read(join(root, file))), hash, file + ' drift')
  }
  const all = [], used = new Set()
  for (const lane of full ? ['dev', 'holdout'] : ['dev']) {
    const { cases, refs } = loadLane(lane)
    const evidence = new Map(refs.map(r => [r.id, r]))
    assert.equal(evidence.size, refs.length)
    for (const r of refs) {
      assert.equal(r.id, Number(r.book.slice(1)) + ':' + r.chunk)
      assert.ok(r.spine >= 1 && r.spine <= books.get(r.book).spines && /^[a-f0-9]{64}$/.test(r.sha256))
      if (lane === 'dev') assert.equal(books.get(r.book).split, 'dev')
    }
    const text = liveDb ? passages(refs, lane === 'dev' ? 'dev' : 'full') : null
    for (const c of cases) {
      validateCase(c, evidence, text)
      assert.equal(c.phase === 'holdout', lane === 'holdout')
      assert.ok(!used.has(c.id), c.id)
      used.add(c.id)
      all.push(c)
    }
    for (const r of refs) assert.ok(cases.some(c => c.expect.evidence.includes(r.id) || c.position?.ref === r.id))
  }
  for (const [phase, n] of Object.entries(release.phases)) {
    if (full || phase !== 'holdout') assert.equal(all.filter(c => c.phase === phase).length, n, phase)
  }
  const pilot = all.filter(c => c.phase === 'pilot')
  for (const [family, n] of Object.entries(release.counts)) {
    assert.ok(pilot.some(c => c.id.startsWith(family + '-')), 'pilot missing ' + family)
    if (full) for (let i = 1; i <= n; i++) assert.ok(used.has(family + '-' + String(i).padStart(2, '0')))
  }
  for (const key of Object.keys(workflows)) assert.ok(all.some(c => c.setup?.workflow === key), key)
  if (full) assert.equal(all.length, Object.values(release.counts).reduce((sum, n) => sum + n, 0))
  for (const pair of new Set(all.filter(c => c.pair).map(c => c.pair))) {
    const group = all.filter(c => c.pair === pair)
    const [early, partial, rewind, late] = group
    assert.equal(group.length, 4)
    assert.deepEqual(group.map(c => c.expect.type), ['ABSTAIN', 'PARTIAL', 'ABSTAIN', 'ANSWER'])
    assert.equal(early.input.question, late.input.question)
    assert.deepEqual(early.position, partial.position)
    assert.deepEqual(early.position, rewind.position)
    assert.ok(early.position.ref === late.position.ref && early.position.visibleChars < late.position.visibleChars)
    assert.deepEqual(rewind.setup.historyAt, late.position)
  }
  return all
}

if (process.argv[1] && resolve(process.argv[1]) === fileURLToPath(import.meta.url)) {
  const liveDb = process.argv.includes('--db')
  const rows = validate({ full: process.argv.includes('--full'), liveDb })
  console.log(release.version, rows.length, 'cases validated;', liveDb ? 'checked against fixture DB' : 'metadata only')
}
