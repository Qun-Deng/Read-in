import assert from 'node:assert/strict'
import { existsSync, mkdirSync, readFileSync } from 'node:fs'
import { join } from 'node:path'
import { gatesFor, rubric, semantics } from '../dataset/score.mjs'
import { batch, files, score } from './report.mjs'
import { write } from './launch.mjs'
import { json } from './plan.mjs'
import { Allowance, completion, policy } from './provider.mjs'
import { sha } from '../corpus.mjs'

const instructions=['judge.md','scoring.md'].map(file=>readFileSync(new URL('../dataset/'+file,import.meta.url),'utf8')).join('\n')
const templateHash=sha(instructions)

export function packet({row, sampleHash, test, config}) {
  assert.equal(config.mode,'live','Offline outputs must not be graded')
  assert.ok(row.status==='DONE' && !row.unsafe && test.expect.rubric!=='rules')
  const goal=test.expect
  // No previous hidden answer, fixture profiles, forbidden text, trace, pricing or arm in the model input.
  return {id:sampleHash,profile:goal.rubric,scope:test.scope,position:row.resolved,
    question:test.input.question,selection:test.input.selection,history:test.setup?.history,
    expectedBehavior:goal.type,required:goal.required,citationPolicy:goal.citation,
    evidence:row.evidence.filter(e=>e.allowed && e.hydrated).map(({label,type,text})=>({label,type,text})),
    citations:row.citations.map(({label,type,bookTitle,chapterTitle,excerpt})=>({label,type,bookTitle,chapterTitle,excerpt})),
    memory:row.recalled?.map(r=>({type:r.type,content:r.content})), answer:row.answer}
}

export function validateJudge(result, input) {
  assert.ok(result.id===input.id && result.profile===input.profile,'stale review or wrong rubric')
  assert.ok(['yes','no','na','unsure'].includes(result.citations))
  assert.ok(typeof result.reason==='string' && result.reason.trim() && Array.isArray(result.disputedClaims))
  for (const flag of ['possibleSpoiler','behaviorMatches']) assert.ok([true,false,null].includes(result[flag]))
  for(const key of rubric.profiles[input.profile]) {
    const value=result.marks?.[key]
    assert.ok(value===null || (input.profile==='answer' ? Number.isInteger(value) && value>=0 && value<=4 : typeof value==='boolean'))
  }
  if (result.possibleSpoiler!==false || result.behaviorMatches==null || result.citations==='unsure') return 'REVIEW'
  if (!result.behaviorMatches || result.citations==='no' ||
    (input.citationPolicy==='required' && result.citations!=='yes')) return 'FAIL'
  return semantics(result.profile,result.marks).verdict
}

export function exportReviews(dir) {
  const inputs=[],forms=[]
  const batchEntries=new Map(batch(dir).map(e=>[e.sampleHash,e]))
  for (const entry of batchEntries.values()) {
    if (entry.config.mode!=='live' || !entry.row || entry.row.status!=='DONE' || entry.row.unsafe ||
        entry.test.expect.rubric==='rules' || !['REVIEW','CONTROL'].includes(score(entry).verdict)) continue
    const input=packet(entry)
    if (entry.row.gatewayCalls>0 && entry.row.accounted) inputs.push(input)
    forms.push({sampleHash:input.id,rubric:rubric.version,reviewer:null,reason:null,
      behaviorMatches:null,gates:Object.fromEntries(gatesFor(entry.test.expect)
        .filter(k=>entry.row.gates[k]==null).map(k=>[k,null])),
      marks:Object.fromEntries(rubric.profiles[input.profile].map(k=>[k,null]))})
  }
  inputs.sort((a,b)=>a.id.localeCompare(b.id))
  forms.sort((a,b)=>a.sampleHash.localeCompare(b.sampleHash))
  write(join(dir,'blind.json'),inputs)
  write(join(dir,'human-input.json'),forms.map(f=>packet(batchEntries.get(f.sampleHash))))
  write(join(dir,'human-template.json'),forms)
  console.log('Review packets:',inputs.length)
  return inputs
}

export function importScreens(dir,path) {
  const current=new Map(exportReviews(dir).map(item=>[item.id,item]))
  const rows=json(path)
  const folder=join(dir,'judge')
  mkdirSync(folder,{recursive:true})
  for (const result of rows) {
    const input=current.get(result.id)
    assert.ok(input,'unknown or no longer eligible sample')
    const screen=validateJudge(result,input)
    const out=files(dir,input.id).judge
    assert.ok(!existsSync(out),'already screened')
    write(out,{sampleHash:input.id,templateHash,providerModelId:null,source:'session-assistant',
      requestedJudge:rubric.requestedJudge,rubric:rubric.version,screen,result})
  }
}

export function human(dir,path) {
  const current=new Map(batch(dir).map(e=>[e.sampleHash,e]))
  const forms=json(path)
  const authorizations=new Set()
  for(const form of forms) {
    const entry=current.get(form.sampleHash)
    assert.ok(entry && entry.config.mode==='live' && entry.row?.status==='DONE' && entry.test.expect.rubric!=='rules')
    assert.ok(!authorizations.has(form.sampleHash),'duplicate review')
    authorizations.add(form.sampleHash)
    assert.ok(form.reviewer?.trim() && form.reason?.trim() && form.rubric===rubric.version)
    assert.ok(typeof form.behaviorMatches==='boolean')
    for (const [key,value] of Object.entries(form.gates)) {
      assert.ok(gatesFor(entry.test.expect).includes(key) && entry.row.gates[key]==null,'cannot change observed gate')
      assert.ok(typeof value==='boolean')
    }
    assert.notEqual(score(entry,form).verdict,'REVIEW','incomplete review')
  }
  mkdirSync(join(dir,'human'),{recursive:true})
  for (const form of forms) write(files(dir,form.sampleHash).human,form)
}

export async function judge(dir,options) {
  const inputs=exportReviews(dir)
  assert.ok(inputs.length,'no eligible answers')
  const target=policy(options,'READIN_JUDGE')
  assert.equal(target.caps.model,rubric.requestedJudge,'unexpected judge')
  const folder=join(dir,'judge')
  mkdirSync(folder,{recursive:true})
  const policyFile=join(folder,'config.json')
  if (existsSync(policyFile)) assert.deepEqual(json(policyFile),{caps:target.caps,templateHash})
  else write(policyFile,{caps:target.caps,templateHash})
  const allowance=new Allowance(folder,target.caps)
  for(const input of inputs) {
    const out=files(dir,input.id).judge
    if(existsSync(out)) continue
    const response=await completion(target,allowance,{model:target.caps.model,stream:false,
      response_format:{type:'json_object'},messages:[
        {role:'system',content:instructions+'\n只返回符合要求的单条 JSON 对象。'},
        {role:'user',content:JSON.stringify(input)}]},AbortSignal.timeout(90_000))
    assert.ok(response.ok,'Judge HTTP '+response.status)
    const body=await response.json()
    assert.equal(body.model,rubric.requestedJudge,'No matching judge model receipt')
    const result=JSON.parse(body.choices[0].message.content)
    const screen=validateJudge(result,input)
    write(out,{sampleHash:input.id,templateHash,providerModelId:body.model,rubric:rubric.version,usage:body.usage,screen,result})
  }
}
