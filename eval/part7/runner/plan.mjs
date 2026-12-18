import assert from 'node:assert/strict'
import { readFileSync, readdirSync } from 'node:fs'
import { join } from 'node:path'
import { createRequire } from 'node:module'
import { fileURLToPath } from 'node:url'
import { home, manifest, readers, sha, verify } from '../corpus.mjs'
import { loadLane, release, validate } from '../dataset/validate.mjs'

export const root = fileURLToPath(new URL('../../../', import.meta.url))
export const runs = join(home, 'runs')
export const json = path => JSON.parse(readFileSync(path))
export const ranking = ['multi-stage','multi-query','child-windows','cross-encoder','child-encoder']
export const tasks = ['entity-recall', 'explain-selection', 'cross-book-compare', 'direct-stats','passage-bigrams','hybrid-bigrams',...ranking]
export function safeName(name) {
  assert.match(name ?? '', /^[a-zA-Z0-9][a-zA-Z0-9_-]{0,59}$/)
  return name
}

export function select(rows, { ids, phase, family, limit } = {}) {
  assert.ok(!phase || ['pilot','dev','holdout','public','all'].includes(phase), 'unknown phase')
  const wanted = ids?.split(',')
  if (wanted) assert.equal(new Set(wanted).size, wanted.length, 'duplicate id')
  const lane = phase || (wanted ? 'all' : 'pilot')
  let chosen = rows.filter(c => (lane === 'all' || lane === c.phase || (lane === 'public' && c.phase !== 'holdout'))
    && (!family || c.id.startsWith(family + '-')) && (!wanted || wanted.includes(c.id)))
  if (wanted) assert.equal(chosen.length, wanted.length, 'unknown id, filtered id or locked holdout')
  if (limit) {
    assert.ok(Number.isSafeInteger(+limit) && +limit > 0)
    chosen = chosen.slice(0, +limit)
  }
  assert.ok(chosen.length, 'no matching cases')
  return chosen
}

export function fingerprint(config) {
  const files = []
  function visit(path) {
    for (const f of readdirSync(join(root, path), {withFileTypes:true})) {
      const next = path + '/' + f.name
      if (f.isDirectory()) visit(next)
      else if (/\.(java|sql|yml|json|mjs|xml|vue|ts|py)$/.test(f.name) && !f.name.endsWith('.test.mjs')) files.push(next)
    }
  }
  visit('backend/src/main')
  visit('backend/src/test/java/com/readingagent/modules/readingagent')
  visit('eval/part7/runner')
  if (config.arms?.B?.includes('evidence-plan')) {
    files.push('eval/part11/rerank.py','eval/part12/run.mjs','eval/part12/sets.mjs')
  }
  if (config.arms?.B?.includes('query-frame')) {
    files.push('eval/part11/rerank.py','eval/part12/rebuild.mjs','eval/part12/metrics.mjs','eval/part12/closure.mjs')
  }
  if (config.ids.some(id=>['cross-25','permission-07'].includes(id))) {
    visit('frontend/src')
    files.push('frontend/package-lock.json')
  }
  files.push('backend/src/test/resources/application.yml', 'backend/pom.xml', 'eval/part7/dataset/judge.md')
  const code = files.sort().map(f => [f, sha(readFileSync(join(root,f),'utf8').replaceAll('\r\n','\n'))])
  return sha(JSON.stringify({ release, code, config }))
}

// Recover the exact visible text at the already-pinned CFI. Never substitute a chapter percentage.
async function anchors(book, users) {
  const require = createRequire(join(root, 'frontend/package.json'))
  const { JSDOM } = require('jsdom')
  const EpubCFI = require('epubjs/lib/epubcfi').default
  const bytes = readFileSync(join(home, book.id + '.epub'))
  verify(book, bytes)
  const data = readFileSync(join(home, book.id + '.json'))
  assert.equal(sha(data), book.mapSha256)
  const map = JSON.parse(data)
  const archive = await require('jszip').loadAsync(bytes)
  const { window } = new JSDOM('')
  const result = {}
  try {
    for (const user of users) {
      const pos = map.positions[user]
      const path = map.sections[pos.spine - 1].path
      const doc = new window.DOMParser().parseFromString(await archive.file(path).async('string'),
        /\.html?$/i.test(path) ? 'text/html' : 'application/xml')
      doc.evaluate = undefined
      const range = new EpubCFI(pos.cfi).toRange(doc)
      assert.ok(range && range.startOffset === pos.offset)
      result[user] = { spine: pos.spine, cfi: pos.cfi, anchor: range.startContainer.data.slice(0,pos.offset).slice(-100) }
    }
  } finally { window.close() }
  return result
}

export async function plan(options) {
  const full = options['unlock-holdout'] === release.version
  if (['all','holdout'].includes(options.phase)) assert.ok(full, 'holdout locked')
  const selected = select(validate({full}), options)
  const roles = {}
  for (const c of selected) {
    if (c.position === 'profile') (roles[c.books[0]] ??= new Set()).add(c.account)
  }
  const books = {}
  for (const b of manifest.books) {
    if (!full && b.split === 'holdout') continue
    books[b.id] = { hash:b.sha256, positions:roles[b.id] ? await anchors(b, roles[b.id]) : {} }
  }
  const refs = loadLane('dev').refs.concat(full ? loadLane('holdout').refs : [])
  const contracts = json(join(root,'eval/part7/dataset/workflows.json'))
  return { cases:selected, books, readers, refs:Object.fromEntries(refs.map(r => [r.id,r])),
    contracts, fixture:full ? 'full' : 'dev' }
}
