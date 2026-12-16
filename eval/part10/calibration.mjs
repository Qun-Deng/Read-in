import assert from 'node:assert/strict'
import {existsSync,mkdirSync,writeFileSync} from 'node:fs'
import {join} from 'node:path'
import {fileURLToPath} from 'node:url'
import {home,sha} from '../part7/corpus.mjs'
import {batch,files,score} from '../part7/runner/report.mjs'
import {json,runs} from '../part7/runner/plan.mjs'
import {packet} from '../part7/runner/judge.mjs'
import {rubric,gatesFor} from '../part7/dataset/score.mjs'

export function agreement(pairs) {
  const binary = new Set(['PASS','FAIL'])
  const usable = pairs.filter(p=>binary.has(p.human)&&binary.has(p.judge))
  const n=usable.length
  const count=f=>usable.filter(f).length
  const positives=count(p=>p.human==='PASS'), predicted=count(p=>p.judge==='PASS')
  const matched=count(p=>p.human===p.judge)
  const expected=n ? (positives*predicted+(n-positives)*(n-predicted))/(n*n) : null
  return {n:pairs.length,paired:n,unpaired:pairs.length-n,
    agreement:n?matched/n:null,kappa:n&&expected<1?(matched/n-expected)/(1-expected):null,
    falsePassRate:n>positives?count(p=>p.human==='FAIL'&&p.judge==='PASS')/(n-positives):null,
    falseFailRate:positives?count(p=>p.human==='PASS'&&p.judge==='FAIL')/positives:null}
}

export function select(entries, target=48) {
  const byHash=(a,b)=>a.sampleHash.localeCompare(b.sampleHash)
  const buckets=Object.values(Object.groupBy([...entries].sort(byHash), e=>e.test.id.split('-')[0]))
  const selected=[]
  for(let i=0;selected.length<target;i++){
    const start=selected.length
    for(const group of buckets) if (group[i] && selected.length<target) selected.push(group[i])
    assert.ok(start<selected.length,'insufficient eligible responses')
  }
  return selected.sort(byHash)
}

if (process.argv[1]===fileURLToPath(import.meta.url)) {
  const lane=process.argv.includes('--part12')?'p12':process.argv.includes('--part11')?'p11':'p10'
  const dir=join(home,'calibration',lane+'-v1')
  const entries=[lane+'-public',lane+'-holdout'].flatMap(n=>{
    const run=join(runs,n)
    assert.ok(!existsSync(join(run,'running')))
    return batch(run).filter(e=>score(e).verdict==='REVIEW'&&e.row?.status==='DONE'&&(lane!=='p10'||e.row.gatewayCalls>0)
      && e.row.accounted&&e.test.expect.rubric!=='rules').map(e=>({...e,run}))
  })
  const chosen=select(entries)
  const hash=sha(JSON.stringify(chosen.map(e=>e.sampleHash)))
  if (process.argv[2]==='prepare') {
    mkdirSync(dir,{recursive:true,mode:0o700})
    const write=(file,value)=>writeFileSync(join(dir,file),JSON.stringify(value,null,2),{flag:'wx',mode:0o600})
    write('inputs.json',chosen.map(packet))
    write('review.json',chosen.map(e=>({sampleHash:e.sampleHash,rubric:rubric.version,reviewer:null,reason:null,
      gates:Object.fromEntries(gatesFor(e.test.expect).filter(k=>e.row.gates[k]==null).map(k=>[k,null])),
      marks:Object.fromEntries(rubric.profiles[e.test.expect.rubric].map(k=>[k,null])),behaviorMatches:null})))
    write('seal.json',{hash})
  }
  assert.ok(['prepare','report'].includes(process.argv[2]))
  assert.equal(json(join(dir,'seal.json')).hash,hash)
  const inputs=json(join(dir,'inputs.json'))
  assert.deepEqual(inputs,JSON.parse(JSON.stringify(chosen.map(packet))))
  const reviews=json(join(dir,'review.json'))
  const pairs=chosen.map((e,i)=>{
    const form=reviews[i]
    assert.equal(e.sampleHash,form.sampleHash)
    const path=files(e.run,e.sampleHash).judge
    const judge=existsSync(path)?json(path):null
    if (judge) assert.equal(judge.sampleHash,e.sampleHash)
    const human=form.reviewer?.trim()&&form.reason?.trim()?score(e,form).verdict:null
    return {human,judge:judge?.screen}
  })
  console.log(JSON.stringify({hash,...agreement(pairs)}))
}
