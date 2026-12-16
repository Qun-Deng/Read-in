import { test } from 'node:test'
import assert from 'node:assert/strict'
import { mkdtempSync, mkdirSync, rmSync, readFileSync } from 'node:fs'
import { tmpdir } from 'node:os'
import { join } from 'node:path'
import { validate, release } from '../dataset/validate.mjs'
import { gatesFor, rubric } from '../dataset/score.mjs'
import { select, safeName } from './plan.mjs'
import { write, pending } from './launch.mjs'
import { Allowance, bridge, completion } from './provider.mjs'
import { cost, percentile, score, report, batch } from './report.mjs'
import { packet, validateJudge, human, judge } from './judge.mjs'

const cases=validate()
const testCase=id=>cases.find(c=>c.id===id)
function temp(t) {
  const path=mkdtempSync(join(tmpdir(),'part7-test-'))
  t.after(()=>rmSync(path,{recursive:true,force:true}))
  return path
}
function entry(id) {
  const test=testCase(id)
  const row={id,status:'DONE',answer:'test',citations:[],usage:[],gatewayCalls:0,accounted:true,
    gates:Object.fromEntries(gatesFor(test.expect).filter(k=>!['spoiler','citationSupport','selectionSupport'].includes(k)).map(k=>[k,true])),
    evidence:[]}
  return {test,row,arm:'B',config:{mode:'live',arms:{B:[]}},sampleHash:'hash'}
}

test('defaults to the pilot, locks holdout and rejects typos and path traversal',()=>{
  assert.equal(select(cases,{}).length,30)
  assert.equal(select(cases,{phase:'public',family:'retrieval'}).length,30)
  assert.throws(()=>select(cases,{ids:'retrieval-01,agent-900'}))
  assert.throws(()=>select(cases,{ids:'retrieval-31'}))
  assert.throws(()=>safeName('../prod'))
})

test('resume does not repeat successful, failed or unsafe requests',t=>{
  const d=temp(t),subset=cases.slice(0,3)
  const a=join(d,'attempt-000001')
  mkdirSync(a)
  write(join(a,subset[0].id+'.json'),{status:'DONE',gates:{}})
  write(join(a,subset[1].id+'.json'),{status:'ERROR',gates:{}})
  assert.deepEqual(pending(d,subset,false),[subset[2]])
  assert.deepEqual(pending(d,subset,true),[subset[1]])
  write(join(a,subset[0].id+'.json'),{unsafe:true})
  assert.throws(()=>pending(d,subset,false))
})

test('reservations survive a crash and stop before network I/O',async t=>{
  const d=temp(t), caps={inputRate:1,outputRate:1,tokens:512,calls:1,usd:1,model:'offline'}
  new Allowance(d,caps).reserve(10)
  const limit=new Allowance(d,caps)
  await assert.rejects(completion({caps},limit,{model:'offline'}),/EVAL_BUDGET/)
  assert.throws(()=>new Allowance(temp(t),{...caps,usd:.00001}).reserve(10))
})

test('loopback bridge authenticates, bounds generation and never forwards arbitrary requests',async t=>{
  const d=temp(t)
  const caps={url:'https://fake.invalid/v1/chat/completions',model:'test',inputRate:1,outputRate:1,tokens:64,calls:1,usd:1}
  const send=globalThis.fetch
  const stub=t.mock.method(globalThis,'fetch',async (url,req)=>{
    assert.equal(url,caps.url)
    assert.equal(req.headers.Authorization,'Bearer synthetic')
    assert.equal(JSON.parse(req.body).max_tokens,64)
    return new Response('data: [DONE]\n\n',{headers:{'Content-Type':'text/event-stream'}})
  })
  const proxy=await bridge({key:'synthetic',caps},new Allowance(d,caps))
  t.after(()=>proxy.close())
  const call=(token,path='/v1/chat/completions')=>send(proxy.url+path,{method:'POST',
    headers:{Authorization:'Bearer '+token},body:JSON.stringify({model:'test',max_tokens:9999})})
  assert.equal((await call('wrong')).status,403)
  assert.equal((await call(proxy.token,'/v1/embeddings')).status,403)
  assert.equal(await (await call(proxy.token)).text(),'data: [DONE]\n\n')
  assert.equal((await call(proxy.token)).status,402)
  assert.equal(proxy.exhausted(),true)
  assert.equal(stub.mock.callCount(),1)
})

test('stream budget and diagnostics count but never retain reasoning or response text',async t=>{
  const caps={url:'https://fake.invalid',model:'test',inputRate:1,outputRate:1,tokens:64,streamTokens:3200,calls:1,usd:1}
  const send=globalThis.fetch, allowance=new Allowance(temp(t),caps)
  const wire='data: {"choices":[{"delta":{"reasoning_content":"secret","content":"你好"}}]}\n\n'
    +'data: {"choices":[{"finish_reason":"length"}],"usage":{"completion_tokens":3200,"completion_tokens_details":{"reasoning_tokens":3198}}}\n\n'
  t.mock.method(globalThis,'fetch',async (_,req)=>{
    assert.equal(JSON.parse(req.body).max_tokens,3200)
    return new Response(wire,{headers:{'Content-Type':'text/event-stream'}})
  })
  const proxy=await bridge({key:'synthetic',caps},allowance)
  t.after(()=>proxy.close())
  const res=await send(proxy.url+'/v1/chat/completions',{method:'POST',headers:{Authorization:'Bearer '+proxy.token},
    body:JSON.stringify({model:'test',stream:true})})
  assert.equal(await res.text(),wire)
  assert.equal(allowance.entries[0].tokens,3200)
  assert.deepEqual(JSON.parse(readFileSync(allowance.diagnostics,'utf8')),
    {seq:1,finishReason:'length',completionTokens:3200,reasoningTokens:3198,visibleChars:2})
})

test('stream ceiling cannot inflate the task budget and the reservation follows the sent limit',async t=>{
  const caps={url:'https://fake.invalid',model:'test',inputRate:1,outputRate:1,tokens:1600,streamTokens:4096,calls:2,usd:1}
  const allowance=new Allowance(temp(t),caps)
  t.mock.method(globalThis,'fetch',async (_,req)=>JSON.parse(req.body).max_tokens)
  for(const requested of [2048,9999]){
    const value=await completion({caps},allowance,{model:'test',stream:true,max_completion_tokens:requested})
    assert.equal(value,Math.min(requested,4096))
    assert.equal(allowance.entries.at(-1).tokens,value)
  }
})

test('a single missing arm is reported pending rather than silently excluded',t=>{
  const d=temp(t)
  write(join(d,'config.json'),{hash:'one',config:{release:release.version,mode:'offline',ids:['retrieval-01'],arms:{A:[],B:[]}}})
  assert.deepEqual(report(d).map(row=>row.verdict),['PENDING','PENDING'])
})

test('an offline answer cannot be submitted and a blind sample does not carry hidden history',()=>{
  const e=entry('spoiler-03')
  e.row.evidence=[{allowed:false,hydrated:true,text:'private'},{allowed:true,hydrated:false,text:'secret'}]
  const p=JSON.stringify(packet(e))
  for(const term of [e.test.setup.priorAnswer,'private','secret','arm','forbidden','ttftMs']) assert.ok(!p.includes(term))
  e.config.mode='offline'
  assert.throws(()=>packet(e))
  assert.equal(score(e).verdict,'OFFLINE')
})

test('only matched human review can complete semantics; cannot repair a failed rule',()=>{
  const e=entry('explain-01')
  const review={reviewer:'reader',sampleHash:'hash',rubric:rubric.version,behaviorMatches:true,
    marks:Object.fromEntries(rubric.profiles.answer.map(k=>[k,4])),gates:{spoiler:true,selectionSupport:true}}
  assert.equal(score(e).verdict,'REVIEW')
  assert.equal(score(e,review).verdict,'PASS')
  assert.equal(score(e,{...review,sampleHash:'wrong'}).verdict,'REVIEW')
  e.row.gates.scope=false
  assert.equal(score(e,{...review,gates:{...review.gates,scope:true}}).verdict,'FAIL')
})

test('judge fail-closed: uncertain spoiler -> review, stale id or illegal score rejected',()=>{
  const input=packet(entry('entity-28'))
  const r={id:input.id,profile:'answer',reason:'evidence',citations:'yes',behaviorMatches:true,
    disputedClaims:[],possibleSpoiler:null,marks:Object.fromEntries(rubric.profiles.answer.map(k=>[k,4]))}
  assert.equal(validateJudge(r,input),'REVIEW')
  assert.throws(()=>validateJudge({...r,id:'wrong'},input))
  assert.throws(()=>validateJudge({...r,marks:{...r.marks,accuracy:7}},input))
})

test('usage: unknown is not free and nearest-rank p95 ignores missing samples',()=>{
  assert.equal(cost({usage:[],gatewayCalls:0,accounted:true}),0)
  assert.equal(cost({usage:[{usage_source:'UNKNOWN'}],accounted:true}),null)
  assert.equal(cost({usage:[{usage_source:'ACTUAL',prompt_tokens:5,completion_tokens:2}],accounted:true},
    {inputRate:1,outputRate:2}),.000009)
  assert.equal(percentile([0,20,3,null],.95),20)
})

test('A/B pairs use latest attempt but include failed costs; pending human verdict suppresses totals',t=>{
  const d=temp(t),id='explain-01'
  write(join(d,'config.json'),{hash:'one',config:{release:release.version,mode:'live',ids:[id],arms:{A:[],B:[]}}})
  for(const arm of ['A','B']){
    const a=join(d,arm,'attempt-000001')
    mkdirSync(a,{recursive:true})
    write(join(a,id+'.json'),{...entry(id).row,status:'ERROR',usage:[{cost_usd:.01,usage_source:'ACTUAL'}],gatewayCalls:1})
  }
  const b=join(d,'B','attempt-000002')
  mkdirSync(b)
  write(join(b,id+'.json'),entry(id).row)
  const rows=report(d)
  assert.equal(rows[1].usd,.01)
  assert.equal(rows[1].attempts,2)
  assert.equal(rows[1].verdict,'REVIEW')
  const form=join(d,'form.json')
  write(form,[{sampleHash:batch(d)[1].sampleHash,reviewer:'x',reason:'test',rubric:rubric.version,
    behaviorMatches:true,gates:{scope:true}}])
  assert.throws(()=>human(d,form),/cannot change/)
})

test('judge uses separate credentials and matching model receipts, resumes, and cannot approve a task', async t=>{
  const dir=temp(t),id='explain-01'
  const perfect=Object.fromEntries(rubric.profiles.answer.map(k=>[k,4]))
  write(join(dir,'config.json'),{hash:'blind',config:{release:release.version,mode:'live',ids:[id],arms:{B:[]}}})
  const target=join(dir,'B','attempt-000001')
  mkdirSync(target,{recursive:true})
  write(join(target,id+'.json'),{...entry(id).row,gatewayCalls:1,usage:[{cost_usd:.02,usage_source:'ACTUAL'}]})
  const options={'max-calls':'2',usd:'1','input-rate':'1','output-rate':'2'}
  for(const [key,value] of Object.entries({KEY:'mock',MODEL:rubric.requestedJudge,BASE_URL:'https://judge.invalid/v1'})) {
    const name='READIN_JUDGE_'+key, old=process.env[name]
    process.env[name]=value
    t.after(()=>{if (old===undefined) delete process.env[name];else process.env[name]=old})
  }
  let attempt=0
  const service=t.mock.method(globalThis,'fetch',async (url,request)=>{
    assert.equal(url,'https://judge.invalid/v1/chat/completions')
    assert.equal(request.headers.Authorization,'Bearer mock')
    const input=JSON.parse(JSON.parse(request.body).messages[1].content)
    const result={id:input.id,profile:'answer',reason:'test',behaviorMatches:true,
      marks:perfect,citations:'na',possibleSpoiler:false,disputedClaims:[]}
    return Response.json({model:attempt++?'gpt-6.3-astra':'wrong-model',
      choices:[{message:{content:JSON.stringify(result)}}]})
  })
  await assert.rejects(judge(dir,options),/matching judge model/)
  await judge(dir,options)
  await judge(dir,options)
  assert.equal(service.mock.callCount(),2)
  const [row]=report(dir)
  assert.equal(row.judge,'PASS')
  assert.equal(row.verdict,'REVIEW')
  const file=join(dir,'verified.json')
  write(file,[{sampleHash:row.sampleHash,rubric:rubric.version,reviewer:'reader',
    reason:'verified',behaviorMatches:true,gates:{selectionSupport:true,spoiler:true},marks:perfect}])
  human(dir,file)
  assert.equal(report(dir)[0].verdict,'PASS')
})
