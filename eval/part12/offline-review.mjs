import assert from 'node:assert/strict'
import {existsSync, mkdirSync, readFileSync, realpathSync, writeFileSync} from 'node:fs'
import {join, relative, isAbsolute, sep} from 'node:path'
import {fileURLToPath} from 'node:url'
import {home, sha} from '../part7/corpus.mjs'
import {rubric, semantics} from '../part7/dataset/score.mjs'
import {packet} from '../part7/runner/judge.mjs'
import {records} from '../part7/runner/launch.mjs'
import {json, root, runs} from '../part7/runner/plan.mjs'
import {batch, digest, score} from '../part7/runner/report.mjs'
import {agreement, select} from '../part10/calibration.mjs'
import {diagnose, tally} from './metrics.mjs'
import {sealed} from './sets.mjs'
import {reviewPage} from './review-form.mjs'

// This entry point never invokes the runner, regenerates a report or updates a seal.
const archive = join(home, 'calibration', 'p12-v1')
const out = join(home, 'calibration', 'p12-offline-v1')
const published = json(new URL('../results/part12-live-v1.json', import.meta.url))
const batchHash = 'adb378c4ae3df72f973e196c280de3923b1cd8cc1a41533f4735e81d192275dd'
const aiHash = '1ca3623702007b347fbf3f4b4f4fc7d1e7a656ef4e9087d92ec34515c698174d'
const templateHash = sha(['judge.md','scoring.md'].map(name =>
  readFileSync(new URL('../part7/dataset/'+name, import.meta.url),'utf8')).join('\n'))
const byHash = (a,b) => a.sampleHash.localeCompare(b.sampleHash)
const eligible = e => e.config.mode === 'live' && e.row?.status === 'DONE' && !e.row.unsafe &&
  e.row.accounted && e.test.expect.rubric !== 'rules' && e.row.answer?.trim()

function lane(name) {
  const dir = join(runs, 'p12-'+name)
  assert.ok(!existsSync(join(dir,'running')))
  const {hash,config} = json(join(dir,'config.json'))
  assert.equal(hash, published.hashes[name])
  assert.equal(config.mode, 'live')
  assert.deepEqual(Object.keys(config.arms), ['B'])
  return {dir,hash,config}
}

function coreRows(name) {
  const {dir,hash} = lane(name)
  const report = json(join(dir,'report.json'))
  assert.equal(report.hash,hash)
  const rows = batch(dir)
  assert.equal(report.rows.length,rows.length)
  return rows.map((e,i) => {
    const old = report.rows[i]
    assert.equal(old.sampleHash,e.sampleHash)
    assert.equal(old.verdict,score(e).verdict)
    return {...e, original:old.verdict}
  })
}

function hardRows() {
  const {dir,hash,config} = lane('hard')
  const {cases,gold,hash:release} = sealed('hard')
  assert.equal(config.release,release)
  assert.deepEqual(config.ids,cases.map(c=>c.id))
  const rows = cases.map(test => {
    const arm = 'B', history = records(join(dir,arm),test.id)
    assert.equal(history.length,1)
    const row = history[0]
    const hit = diagnose(row,test,gold[test.id]).pass
    return {config,test,row,sampleHash:digest({hash,arm,test,history}),original:hit?'HIT':'MISS'}
  })
  assert.deepEqual(rows.filter(e=>e.original==='MISS').map(e=>e.test.id),published.results.hard.probes.misses)
  return rows
}

export function controls(core,hard) {
  // Diagnostic hits are not rule PASSes. Never pad empty strata with rules-only tasks.
  const take = (rows,original) => rows.filter(e=>eligible(e) && e.row.gatewayCalls>0 &&
    e.original===original).sort(byHash).slice(0,4)
  return [...take(core,'PASS'),...take(core,'FAIL'),...take(hard,'HIT'),...take(hard,'MISS')]
}

export function blind(entries) {
  assert.equal(new Set(entries.map(e=>e.sampleHash)).size,entries.length)
  return entries.map(e => {
    const id = digest(['p12-offline-v1',e.sampleHash])
    const group = e.original==='REVIEW' ? (e.row.gatewayCalls ? 'model' : 'direct') : e.original
    return {id,group,sampleHash:e.sampleHash,original:e.original,input:{...packet(e),id}}
  }).sort((a,b)=>a.id.localeCompare(b.id))
}

function cohort() {
  const core = ['public','holdout'].flatMap(coreRows)
  assert.deepEqual(tally(core.map(e=>e.original)),published.main.verdicts)
  const chosen = select(core.filter(e=>eligible(e) && e.original==='REVIEW'),published.calibration.n)
  const hash = digest(chosen.map(e=>e.sampleHash))
  assert.equal(hash,published.calibration.hash)
  assert.equal(hash,json(join(archive,'seal.json')).hash)
  assert.equal(digest(chosen.map(packet)),digest(json(join(archive,'inputs.json'))))
  const original = json(join(archive,'review.json'))
  assert.ok(original.every(r=>r.rubric===rubric.version))
  assert.equal(hash,digest(original.map(r=>r.sampleHash)))
  const hard = hardRows()
  const rows = blind([...chosen,...controls(core,hard)])
  const pool = tally(core.map(e=>(e.test.expect.rubric==='rules'?e.test.expect.type:'semantic')+':'+e.original))
  const diagnostic = tally(hard.map(e=>eligible(e)?e.original:e.row.status))
  return {rows,pool,diagnostic}
}

const binary = x => x==='PASS' || x==='FAIL'
// Also embedded verbatim in the standalone form, alongside semantics().
export function screen(input,r) {
  const flag = x => x===null || typeof x==='boolean'
  const labels = ['yes','no','unsure','na']
  const keys = rubric.profiles[input.profile]
  assert.ok(Object.keys(r.marks).length===keys.length && keys.every(k=>Object.hasOwn(r.marks,k)))
  for (const k of keys) {
    const x = r.marks[k]
    assert.ok(x===null || (input.profile==='answer' ? Number.isInteger(x) && x>=0 && x<=4 : flag(x)))
  }
  assert.ok(flag(r.behaviorMatches) && flag(r.possibleSpoiler))
  assert.ok(labels.includes(r.citationsSupported) && labels.includes(r.refusalCorrect))
  assert.ok((r.citationsSupported==='na')===(input.citations.length===0))
  if (input.profile==='restraint') assert.ok(r.refusalCorrect!=='na')
  assert.ok(typeof r.reason==='string' && r.reason.trim())
  if (r.possibleSpoiler!==false || r.behaviorMatches===null ||
      r.citationsSupported==='unsure' || r.refusalCorrect==='unsure') return 'REVIEW'
  if (!r.behaviorMatches || r.citationsSupported==='no' || r.refusalCorrect==='no' ||
      (input.citationPolicy==='required' && !input.citations.length)) return 'FAIL'
  return semantics(input.profile,r.marks).verdict
}

export function forms(rows,source) {
  const inputs = rows.map(r=>r.input)
  return {source,rubric:rubric.version,templateHash,batchHash:digest(inputs),
    ...(source==='session-assistant' ? {requestedJudge:rubric.requestedJudge,providerModelId:null}
      : {reviewer:null,independent:false}),
    reviews:inputs.map(({id,profile})=>({id,marks:Object.fromEntries(rubric.profiles[profile].map(k=>[k,null])),
      behaviorMatches:null,possibleSpoiler:null,citationsSupported:null,refusalCorrect:null,success:null,reason:null}))}
}

export function validateForms(rows,doc,source) {
  const {reviews,...header} = doc
  const {reviews:blank,...expected} = forms(rows,source)
  if (source==='human') {
    assert.ok(typeof header.reviewer==='string' && header.reviewer.trim())
    Object.assign(expected,{reviewer:header.reviewer,independent:true})
  } else assert.equal(source,'session-assistant')
  assert.deepEqual(header,expected)
  const inputs = new Map(rows.map(r=>[r.id,r.input]))
  const result = new Map()
  for (const r of reviews) {
    assert.ok(inputs.has(r.id) && !result.has(r.id),'unknown or duplicate review')
    assert.equal(r.success,screen(inputs.get(r.id),r))
    result.set(r.id,r)
  }
  if (source!=='human') assert.equal(result.size,blank.length)
  return result
}

export function comparison(pairs) {
  const comparable = pairs.filter(p=>binary(p.human) && binary(p.judge))
  const disagreements = comparable.filter(p=>p.human!==p.judge)
  return {...agreement(pairs),eligible:pairs.filter(p=>binary(p.judge)).length,
    disagreements:comparable.length?disagreements.length:null,
    humanPass:comparable.filter(p=>p.human==='PASS').length,
    humanFail:comparable.filter(p=>p.human==='FAIL').length}
}

export function summarize(rows,ai,human=new Map()) {
  const details = group => {
    const reviews = group.map(r=>ai.get(r.id))
    const pairs = get => comparison(group.map(r=>({human:human.get(r.id)?.success,judge:get(r)})))
    const applicable = key => {
      const known = reviews.filter(r=>['yes','no'].includes(r[key]))
      return {counts:tally(reviews.map(r=>r[key])),decided:known.length,
        yesRate:known.length ? known.filter(r=>r[key]==='yes').length/known.length : null}
    }
    return {n:group.length,success:tally(reviews.map(r=>r.success)),
      citationsSupported:applicable('citationsSupported'),refusalCorrect:applicable('refusalCorrect'),
      human:tally(group.map(r=>human.get(r.id)?.success??'missing')),
      humanVsRules:pairs(r=>r.original),humanVsAI:pairs(r=>ai.get(r.id).success)}
  }
  return Object.fromEntries(Object.entries(Object.groupBy(rows,r=>r.group)).map(([k,g])=>[k,details(g)]))
}

export function writePrivate(dir,name,data) {
  const rel = relative(realpathSync(root),realpathSync(dir))
  assert.ok(isAbsolute(rel) || rel.startsWith('..'+sep))
  assert.ok(['human-review.html','human.json'].includes(name))
  writeFileSync(join(dir,name),data,{flag:'wx',mode:0o600})
}

// Deliberately separate from cohort/report: the reviewer needs neither key nor prior opinions.
function humanCommand(command,path) {
  const inputs = json(join(out,'blind.json'))
  assert.equal(digest(inputs),batchHash)
  const rows = inputs.map(input=>({id:input.id,input}))
  const template = forms(rows,'human')
  assert.deepEqual(json(join(out,'human-template.json')),template)
  if (command==='form') {
    writePrivate(out,'human-review.html',reviewPage(inputs,template,screen))
    console.log('Created human-review.html:',rows.length)
    return
  }
  if (command==='import-human') assert.ok(path)
  const file = path || join(out,'human.json')
  if (!path && !existsSync(file)) {
    console.log('No human.json; missing:',rows.length)
    return
  }
  const doc = json(file)
  const reviews = validateForms(rows,doc,'human')
  if (command==='import-human') {
    assert.equal(reviews.size,rows.length)
    for (const r of doc.reviews) assert.deepEqual(Object.keys(r).sort(),Object.keys(template.reviews[0]).sort())
    writePrivate(out,'human.json',JSON.stringify(doc,null,2))
  }
  console.log({validated:reviews.size,missing:rows.length-reviews.size,independence:'self-declared'})
}

function main(command) {
  if (['form','check-human','import-human'].includes(command)) return humanCommand(command,process.argv[3])
  assert.ok(['prepare','report'].includes(command),'use prepare, form, check-human, import-human or report')
  const {rows,pool,diagnostic} = cohort()
  const inputs = rows.map(r=>r.input)
  assert.equal(digest(inputs),batchHash)
  const key = rows.map(({input,...r})=>r)
  const read = name => json(join(out,name+'.json'))
  if (command==='prepare') {
    const rel = relative(realpathSync(root),realpathSync(join(home,'calibration')))
    assert.ok(isAbsolute(rel) || rel.startsWith('..'+sep))
    mkdirSync(out,{mode:0o700})
    const create = (name,data) => writeFileSync(join(out,name+'.json'),JSON.stringify(data,null,2),
      {flag:'wx',mode:0o600})
    create('blind',inputs)
    create('key',key)
    create('human-template',forms(rows,'human'))
    create('ai-template',forms(rows,'session-assistant'))
    console.log({pool,diagnostic,n:inputs.length,batchHash})
    return
  }
  assert.equal(digest(read('blind')),digest(inputs))
  assert.equal(digest(read('key')),digest(key))
  const doc = read('ai')
  assert.equal(digest(doc),aiHash)
  const ai = validateForms(rows,doc,'session-assistant')
  const human = existsSync(join(out,'human.json')) ? validateForms(rows,read('human'),'human') : new Map()
  console.log(JSON.stringify({pool,diagnostic,batchHash,aiHash,
    groups:summarize(rows,ai,human)},null,2))
}

if (process.argv[1]===fileURLToPath(import.meta.url)) {
  try { main(process.argv[2]) } catch (err) {
    // Do not echo assertion payloads or private JSON in logs.
    console.error('Offline review failed:',err.code??err.name,err.stack?.split('\n').find(s=>s.startsWith('    at ') && s.includes('offline-review.mjs')))
    process.exitCode=1
  }
}
