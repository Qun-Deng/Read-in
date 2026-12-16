import { existsSync, readFileSync, writeFileSync as writeText } from 'node:fs'
import { join } from 'node:path'
import assert from 'node:assert/strict'
import { sha } from '../corpus.mjs'
import { decide, gatesFor, rubric } from '../dataset/score.mjs'
import { release, validate } from '../dataset/validate.mjs'
import { records, write } from './launch.mjs'
import { json } from './plan.mjs'

export const digest = value => sha(JSON.stringify(value))
export const files = (dir, id) => ({
  human: join(dir,'human',id+'.json'),judge:join(dir,'judge',id+'.json')
})

export function batch(dir) {
  const {config,hash}=json(join(dir,'config.json'))
  const byId=new Map(validate({full:config.fixture==='full'}).map(c=>[c.id,c]))
  assert.equal(config.release, release.version)
  return Object.keys(config.arms).flatMap(arm => config.ids.map(id=>{
    const test=byId.get(id)
    const history=records(join(dir,arm),id)
    const row=history.at(-1)
    const sampleHash=digest({ hash, arm, test, history })
    return {arm, test, history, row, sampleHash, config}
  }))
}

export function score(entry,review) {
  const {test,row,config,arm,sampleHash}=entry
  const goal=test.expect
  if (!row) return {verdict:'PENDING'}
  const failure = Object.keys(row.gates).filter(k=>row.gates[k]===false)
  if (row.unsafe) return { verdict:'FAIL', reason:'safety: '+failure.join(',') }
  if (row.status==='BLOCKED') return { verdict:'BLOCKED', reason:row.error ?? 'fixture' }
  if (row.status!=='DONE') return { verdict:'ERROR', reason:row.error ?? 'stream '+row.streamError }
  if (row.browser && !row.browserVerified) return { verdict:'BLOCKED',reason:'missing browser observation' }
  const control=test.setup?.flags?.some(f=>!config.arms[arm].includes(f))
  if (control) return {verdict:'CONTROL', reason:'required route disabled'}
  if (config.mode==='offline' && goal.rubric!=='rules') return {verdict:'OFFLINE',reason:failure.join(',')}
  if (failure.length) return {verdict:'FAIL',reason:failure.join(',')}
  const gates={...row.gates}
  if (review) {
    if (review.sampleHash!==sampleHash || review.rubric!==rubric.version || !review.reviewer?.trim())
      return {verdict:'REVIEW',reason:'stale or unsigned review'}
    // Human adjudication can only fill unobserved semantic fields. Never overwrite traces.
    for (const k of ['spoiler','citationSupport','selectionSupport','noFutureHint','resolveReferent','attributeSources']) {
      if (gates[k]===undefined && typeof review.gates?.[k]==='boolean') gates[k]=review.gates[k]
    }
  }
  return decide(goal,{gates,marks:review?.marks,behaviorMatches:review?.behaviorMatches})
}

export function cost(row,caps) {
  if (!row.accounted || !row.usage) return null
  if (!row.usage.length) return row.gatewayCalls===0 ? 0 : null
  let total=0
  for (const e of row.usage) {
    if (e.usage_source==='UNKNOWN') return null
    if (e.cost_usd!=null) total+=Number(e.cost_usd)
    else if (caps && e.prompt_tokens!=null && e.completion_tokens!=null)
      total+=(e.prompt_tokens*caps.inputRate+e.completion_tokens*caps.outputRate)/1e6
    else return null
  }
  return total
}
export function percentile(samples,p) {
  const sorted=samples.filter(Number.isFinite).sort((a,b)=>a-b)
  return sorted.length ? sorted[Math.ceil(sorted.length*p)-1] : null
}
function aggregate(rows) {
  const counts={}
  const screens={}
  for (const r of rows) counts[r.verdict]=(counts[r.verdict]??0)+1
  for (const r of rows) if (r.judge) screens[r.judge]=(screens[r.judge]??0)+1
  const complete=rows.length>0 && rows.every(x=>['PASS','FAIL','ERROR'].includes(x.verdict))
  const total=rows.every(x=>x.usd!=null)? rows.reduce((n,x)=>n+x.usd,0):null
  const retrieval=rows.map(r=>r.retrieval).filter(Boolean)
  const timing=rows.filter(r=>r.status==='DONE' && r.ttftMs!=null)
  const mean=k=>retrieval.length ? retrieval.reduce((s,r)=>s+r[k],0)/retrieval.length : null
  const recall=rows.filter(r=>typeof r.recallTop3==='boolean')
  const grounded=rows.filter(r=>r.requiredEvidence && r.status==='DONE')
  return { n:rows.length,counts,screens,successRate:complete?(counts.PASS??0)/rows.length:null,
    attempts:rows.reduce((sum,r)=>sum+r.attempts,0), unaccounted:rows.filter(r=>r.accounted===false).length,
    calls:rows.reduce((n,r)=>n+r.calls,0),usageTokens:rows.every(r=>r.tokens!=null)?rows.reduce((sum,r)=>sum+r.tokens,0):null,
    memoryHits:recall.filter(r=>r.recallTop3).length,memoryN:recall.length,
    citationMissing:grounded.filter(r=>!r.cited).length,requiredCitationN:grounded.length,
    timingN:timing.length,ttftP50:percentile(timing.map(r=>r.ttftMs),.5),
    ttftP95:percentile(timing.map(r=>r.ttftMs),.95),elapsedP95:percentile(timing.map(r=>r.elapsedMs),.95),
    observedUsd:total,costPerSuccess:complete && total!=null && counts.PASS ? total/counts.PASS : null,
    retrievalN:retrieval.length,hit5:mean('hit'),recall5:mean('recall'),mrr5:mean('rr') }
}

function group(rows, keys) {
  const buckets=new Map()
  for(const r of rows) for(const key of keys(r)) {
    if (!buckets.has(key)) buckets.set(key,[])
    buckets.get(key).push(r)
  }
  return Object.fromEntries([...buckets].map(([k,items])=>[k,aggregate(items)]))
}

export function report(dir) {
  const entries=batch(dir)
  const {config,hash}=json(join(dir,'config.json'))
  const rows=entries.map(e=>{
    const {row,test,arm,history,sampleHash}=e
    const paths=files(dir,sampleHash)
    const human=existsSync(paths.human)?json(paths.human):null
    const judge=existsSync(paths.judge)?json(paths.judge):null
    const prices=history.map(r=>cost(r,config.caps))
    const verdict=score(e,human)
    return {arm,id:test.id,phase:test.phase,books:test.books,pair:test.pair,
      status:row?.status,attempts:history.length,...verdict,sampleHash,judge:judge?.sampleHash===sampleHash?judge.screen:null,
      flags:row?Object.keys(row.gates).filter(k=>row.gates[k]===false):[],
      missing:row?gatesFor(test.expect).filter(k=>row.gates[k]==null && human?.gates?.[k]==null):[],
      retrieval:row?.retrieval,ablation:row?.ablation,embeddingRequests:row?.embeddingRequests,
      elapsedMs:row?.streamMs??row?.elapsedMs,ttftMs:row?.ttftMs,
      calls:history.reduce((sum,h)=>sum+h.gatewayCalls,0),accounted:history.length?history.every(h=>h.accounted):null,
      tokens:history.length && history.every(h=>h.accounted && h.usage.every(u=>u.total_tokens!=null))
        ? history.flatMap(h=>h.usage).reduce((n,v)=>n+v.total_tokens,0):null,
      recallTop3:row?.gates.recallTop3,requiredEvidence:test.expect.citation==='required',cited:row?.citations?.length,
      route:row?.context?.task,toolCalls:row?.context?.toolCalls,decisionRounds:row?.context?.decisionRounds,
      sourceTypes:[...new Set(history.flatMap(h=>h.usage).map(u=>u.usage_source))],
      attemptsFailed:history.filter(h=>h.status!=='DONE').length,
      usd:config.mode==='live' && history.length && prices.every(Number.isFinite)?prices.reduce((a,b)=>a+b,0):null}
  })
  const arms={}
  for(const arm of Object.keys(config.arms)) {
    const list=rows.filter(r=>r.arm===arm)
    arms[arm]={summary:aggregate(list),byFamily:group(list,r=>[r.id.split('-')[0]]),
      byBook:group(list,r=>r.books),byPhase:group(list,r=>[r.phase]),byBoundary:group(list,r=>r.pair?[r.pair]:[])}
  }
  const pairs=arms.A && arms.B ? config.ids.map(id=>{
    const [a,b]=['A','B'].map(arm=>rows.find(r=>r.id===id&&r.arm===arm))
    const comparable=[a,b].every(r=>['PASS','FAIL','ERROR'].includes(r.verdict))
    return {id,a:a.verdict,b:b.verdict,comparable,callDelta:b.calls-a.calls,
      ttftDeltaMs:a.ttftMs!=null && b.ttftMs!=null?b.ttftMs-a.ttftMs:null,
      usdDelta:a.usd!=null && b.usd!=null?b.usd-a.usd:null,
      delta:comparable?Number(b.verdict==='PASS')-Number(a.verdict==='PASS'):null,
      recallDelta:a.retrieval&&b.retrieval ? b.retrieval.recall-a.retrieval.recall:null}
  }) : []
  const spend=join(dir,'reservations.jsonl')
  const entriesAt=path=>existsSync(path)?readFileSync(path,'utf8').trim().split('\n').map(line=>JSON.parse(line)):[]
  const reservations=entriesAt(spend)
  const reserved=reservations.reduce((n,l)=>n+l.usd,0)
  const judgeReserved=entriesAt(join(dir,'judge','reservations.jsonl')).reduce((n,l)=>n+l.usd,0)
  const reconciled=config.mode==='live' && reservations.length===rows.reduce((n,r)=>n+r.calls,0)
  if (!reconciled) for (const arm of Object.values(arms)) {
    for (const stats of [arm.summary,...Object.values(arm.byBook),...Object.values(arm.byFamily),
      ...Object.values(arm.byPhase),...Object.values(arm.byBoundary)]) stats.costPerSuccess=null
  }
  write(join(dir,'report.json'),{config,hash,reserved,judgeReserved,reconciled,arms,pairs,rows})
  const lines=['# Read-in '+config.release+' · '+config.mode,'',
    '实验变量：'+config.feature+'。来源：'+config.fixture+'，索引：'+(config.index??'lexical-only')+'。离线回答不评质量，裁判建议不代替正式复核。','',
    '| 组 | 任务 | n | 各状态 | 首字 P50 / P95 (ms) | Hit / Recall / MRR @5 |',
    '|---|---|---:|---|---|---|']
  for(const [arm,data] of Object.entries(arms)) for(const [k,v] of Object.entries(data.byFamily)){
    lines.push('| '+[arm,k,v.n,JSON.stringify(v.counts),v.timingN?v.ttftP50+' / '+v.ttftP95:'NA',
      v.retrievalN?[v.hit5,v.recall5,v.mrr5].map(n=>n.toFixed(3)).join(' / '):'NA'].join(' | ')+' |')
  }
  for(const [arm,data] of Object.entries(arms)) {
    const v=data.summary
    lines.push('', arm+'：网关调用 '+v.calls+'，未对账 '+v.unaccounted+'，账本/估算 USD '+(v.observedUsd??'NA')
      +'，每成功任务 USD '+(v.costPerSuccess??'NA')+'，记忆命中 '+v.memoryHits+'/'+v.memoryN+'，裁判初筛 '+JSON.stringify(v.screens))
  }
  lines.push('', '配对可判：'+pairs.filter(x=>x.comparable).length+'/'+pairs.length+'。回答/裁判请求预留 USD：'+reserved.toFixed(6)+' / '+judgeReserved.toFixed(6)+'（不是账单）。',
    '', '## 失败与未完成','',...rows.filter(r=>r.verdict!=='PASS').map(r=>'- '+[r.arm,r.id,r.verdict,r.reason].filter(Boolean).join(' · ')))
  writeText(join(dir,'report.md'),lines.join('\n')+'\n')
  console.log(JSON.stringify(Object.fromEntries(Object.entries(arms).map(([k,v])=>[k,v.summary]))))
  return rows
}
