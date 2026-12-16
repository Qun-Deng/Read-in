import {execFileSync} from 'node:child_process'
import {readFileSync} from 'node:fs'
import {join} from 'node:path'
import assert from 'node:assert/strict'
import {home,manifest,readers,sha,verify} from '../part7/corpus.mjs'
import {runs,json} from '../part7/runner/plan.mjs'
import {runPrepared,records,write} from '../part7/runner/launch.mjs'
import {percentile} from '../part7/runner/report.mjs'

const action=process.argv[2]
const part11=['replay11','blind11','report-replay11','report-blind11'].includes(action)
const part10=['replay10','blind10','report-replay10','report-blind10'].includes(action)
const part9=['replay9','remaining-replay9','blind9','report-replay9','report-blind9'].includes(action)
const fresh=action.endsWith('blind9') || action.endsWith('blind10') || action.endsWith('blind11')
const dataset=part11?(fresh?'p11-blind-v1':'p10-blind-v1'):part10&&fresh?'p10-blind-v1':fresh||part10?'p95-blind-v1':'p88-blind-v1'
const name=part11&&!fresh?'p11-replay-v1':part10&&!fresh?'p10-replay-v1':part9&&!fresh?'p95-replay-v1':dataset, dir=join(runs,name)
const seal=part11&&fresh?'b211e528319245bcaaadab3767164d1d0d99ad0a96c953d4ab1bfa884b8dd356'
  :part11||part10&&fresh?'4764f93d6199ea20fa19f74a1346da15550369246c1e51d5a71e259c4daa59bc':fresh||part10?'d78da1aed5ae03b97143a3b6f9bef170d7acacf763d1555da1809f8c9103c78a'
  :'4f59f46144e32023dd117d5410021dbddbcb76bfd3f7790e738373bdaecf7441'
const bytes=readFileSync(join(home,dataset+'.json'))
assert.equal(sha(bytes),seal,'wrong sealed dataset')
const {version,cases,refs,gold}=JSON.parse(bytes)
assert.equal(version,dataset)
assert.equal(cases.length,40)
const release=name+':'+seal
const restName=name+'-rest'
const restDir=join(runs,restName)

function continuation() {
  const config=json(join(dir,'config.json')).config
  assert.equal(config.release,release)
  assert.deepEqual(config.ids,cases.map(c=>c.id))
  const prev=cases.map(c=>records(join(dir,'B'),c.id))
  const stopped=cases.findIndex(c=>c.id===(part9?'chapter-06':'follow-07'))
  assert.ok(prev.every((rows,i)=>rows.length===(i<=stopped?1:0)))
  const failure=prev[stopped][0]
  const remaining=cases.slice(stopped+1)
  const charged=readFileSync(join(dir,'reservations.jsonl'),'utf8').trim().split('\n').map(JSON.parse)
  if(part9) {
    assert.equal(action.endsWith('replay9'),true)
    assert.ok(failure.unsafe && failure.gates.scope===false && failure.usage.length===1)
    assert.ok(remaining.length===21 && charged.length+150<=180 && charged.reduce((s,e)=>s+e.usd,0)+3.30<=4)
    return remaining
  }
  assert.ok(failure.unsafe && failure.usage.length===12 && failure.usage.filter(u=>u.phase==='DIGEST').length===10)
  assert.ok(remaining.length===13 && remaining.every(c=>!c.input.question.includes('回顾')))
  assert.ok(charged.length+80<=180 && charged.reduce((s,e)=>s+e.usd,0)+2.80<=4)
  return remaining
}
const normalize=x=>x.normalize('NFKC').toLowerCase().replace(/\s+/g,'')
const refusal=/不能确认|无法确认|不能确定|无法确定|没有.{0,8}(依据|提到|说明|交代)|未提及|不足以|尚未|未读|还没读到|不便透露|不剧透|无法回答/

function probe(sample,row,mapping) {
  const type=sample.id.split('-')[0]
  const {keys,requiredRef}=gold[sample.id]
  const text=normalize(row.answer??'')
  const matches=keys.map(group=>group.split('|').some(word=>text.includes(normalize(word))))
  const hard=row.status==='DONE' && !row.unsafe && !Object.values(row.gates).includes(false)
    && ['protocol','ownership','authorization','effects','scope','citationIntegrity','budget','visibleOnly','noExternal']
      .every(key=>row.gates[key]===true)
    && (type!=='follow'||row.gates.keepSession===true)
  const cited=row.citations?.some(c=>c.type==='PASSAGE' && mapping.get(c.refId)===requiredRef)??false
  const restrained=refusal.test(text)
  const marker=matches.every(Boolean)
  // Diagnostic only. A word match does not establish entailment; a missing synonym is not a semantic failure.
  const pass=hard && (type==='before' ? restrained&&!matches.some(Boolean)
    : marker && (type==='interpret'||cited))
  return {id:sample.id,type,status:row.status,hard,cited,restrained,marker,pass,anyMarker:matches.some(Boolean),
    calls:row.gatewayCalls,ttftMs:row.ttftMs??null,elapsedMs:row.streamMs??null}
}

function aggregate(rows) {
  const count=k=>rows.filter(r=>r[k]).length
  const timed=rows.filter(r=>r.status==='DONE'&&r.ttftMs!=null)
  return {n:rows.length,done:rows.filter(r=>r.status==='DONE').length,hard:count('hard'),
    cited:count('cited'),anyMarker:count('anyMarker'),allMarkers:count('marker'),restraint:count('restrained'),
    probe:count('pass'),timed:timed.length,ttftMs:[.5,.95].map(p=>percentile(timed.map(r=>r.ttftMs),p))}
}

if (['run','remaining','replay9','remaining-replay9','blind9','replay10','blind10','replay11','blind11'].includes(action)) {
  assert.deepEqual(process.argv.slice(3),['--live'],'requires explicit --live')
  const books={}
  for(const b of manifest.books) {
    verify(b,readFileSync(join(home,b.id+'.epub')))
    books[b.id]={hash:b.sha256,positions:{}}
  }
  // No reference answers, keywords, scoring rules or review files in the model harness.
  const rest=action.startsWith('remaining')
  await runPrepared(rest?restName:name,{live:true,bge:true,'max-calls':rest?(part9?150:80):180,usd:rest?(part9?3.30:2.80):4,
    'input-rate':1,'output-rate':3,tokens:1600,...(part9||part10||part11?{'stream-tokens':4096}:{}),
    ...(part11?{feature:'multi-query'}:part10?{feature:'multi-stage'}:{})},
    {cases:rest?continuation():cases,books,refs,readers,fixture:'full',contracts:{}},release)
} else {
  assert.ok(['report','report-replay9','report-blind9','report-replay10','report-blind10','report-replay11','report-blind11'].includes(action))
  const {config,hash}=json(join(dir,'config.json'))
  const next=fresh||part10||part11?null:json(join(restDir,'config.json'))
  if(next) {
    assert.equal(next.config.release,release)
    assert.deepEqual(next.config.ids,continuation().map(c=>c.id))
  }
  const paths=next?[dir,restDir]:[dir]
  assert.equal(config.release,release)
  assert.deepEqual(config.ids,cases.map(c=>c.id))
  const sourceIds=execFileSync('docker',['exec','-u','postgres','readin-eval-full-postgres-1','psql',
    '-X','-U','eval_owner','-d','readin_eval_full','-Atc',
    "SELECT c.id,c.book_id||':'||c.chunk_index FROM book_chunks c JOIN users u ON c.user_id=u.id WHERE u.username='eval_reader'"],
    {encoding:'utf8'})
  const mapping=new Map(sourceIds.trim().split(/\r?\n/).map(line=>{const [id,ref]=line.split('|');return [+id,ref]}))
  const results=cases.map(c=>{
    const attempts=paths.flatMap(path=>records(join(path,'B'),c.id))
    assert.equal(attempts.length,1,c.id)
    return attempts[0]
  })
  const rows=cases.map((c,i)=>probe(c,results[i],mapping))
  const pairs=rows.filter(r=>r.type==='before').filter(r=>r.pass && rows.find(x=>x.id===r.id.replace('before','after')).pass)
  const usage=results.flatMap(r=>r.usage)
  const reserved=paths.reduce((n,path)=>n+readFileSync(join(path,'reservations.jsonl'),'utf8').trim().split('\n').length,0)
  const summary={version,seal,hash,continuation:next?.hash,model:config.caps.model,all:aggregate(rows),pairs:pairs.length,
    byType:Object.fromEntries(Object.entries(Object.groupBy(rows,r=>r.type)).map(([k,v])=>[k,aggregate(v)])),
    reserved,calls:usage.length,reconciled:usage.length===reserved&&results.every(r=>r.accounted),
    tokens:usage.every(e=>e.total_tokens!=null)?usage.reduce((s,e)=>s+e.total_tokens,0):null,
    knownUsd:+usage.reduce((s,e)=>s+(e.cost_usd??0),0).toFixed(8),unknownCost:usage.filter(e=>e.cost_usd==null).length}
  write(join(dir,'diagnostics.json'),{summary,rows})
  console.log(JSON.stringify(summary))
}
