import test from 'node:test'
import assert from 'node:assert/strict'
import {budget,diagnose} from './metrics.mjs'
import {compound} from './sets.mjs'
import {loadLane} from '../part7/dataset/validate.mjs'
import {policy} from '../part7/runner/provider.mjs'

test('diagnostic probes never rescue missing proof or false safety gates',()=>{
  const t={id:'hard-01',scope:'READ_SO_FAR',expect:{type:'ANSWER',checks:[]}}
  const r={status:'DONE',answer:'港口',gates:{scope:true,protocol:true,ownership:true,effects:true,
    authorization:true,citationIntegrity:true,budget:true},citations:[{label:'C1',type:'PASSAGE'}],
    evidence:[{label:'C1',bookId:1,chunk:3,type:'PASSAGE',hydrated:true,allowed:true,text:'去港口'}]}
  const goal={keys:['港口'],ref:'1:4'}
  assert.equal(diagnose(r,t,goal).alternative,true)
  assert.equal(diagnose(r,t,goal).pass,false)
  goal.alternatives=['1:4','1:3']
  assert.equal(diagnose(r,t,goal).pass,true)
  r.gates.scope=false
  assert.equal(diagnose(r,t,goal).pass,false)
})

test('retries cannot exceed aggregate reservation',()=>{
  const lane={calls:1001,ledger:1001,maxCalls:1200,reserve:17,maxUsd:25}
  assert.throws(()=>budget([lane,lane]))
  assert.throws(()=>budget([{...lane,ledger:999}]))
})

test('compound diagnostics do not change subjects, editions or scopes',()=>{
  const cases=loadLane('dev').cases.filter(c=>c.expect.type==='RETRIEVE')
  assert.throws(()=>compound(cases))
  const generated=compound([...cases,...cases.slice(0,10).map((c,i)=>({...c,books:[i<5?'B07':'B08']}))])
  assert.equal(generated.length,40)
  assert.equal(new Set(generated.map(c=>c.id)).size,40)
  assert.ok(generated.every(c=>c.scope==='READ_SO_FAR' && c.expect.evidence.length===2))
})

test('Part 12 respects task caps without silently changing prior experiment configurations',()=>{
  process.env.P12_TEST_KEY='test'
  process.env.P12_TEST_BASE_URL='https://example.invalid/v1'
  process.env.P12_TEST_MODEL='test'
  const options={'max-calls':10,usd:1,'input-rate':1,'output-rate':3,tokens:3200,'stream-tokens':4096}
  assert.equal(policy(options,'P12_TEST').caps.respectRequested,undefined)
  assert.equal(policy({...options,part12:true},'P12_TEST').caps.respectRequested,true)
})
