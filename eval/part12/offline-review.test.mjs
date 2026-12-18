import test from 'node:test'
import assert from 'node:assert/strict'
import {blind,controls,forms,screen,summarize,validateForms} from './offline-review.mjs'
import {publicSummary,traceCounts,transitions} from './offline-summary.mjs'

function entry(sampleHash,original='REVIEW',calls=1) {
  return {sampleHash,original,config:{mode:'live',version:'hidden'},arm:'hidden',
    test:{scope:'SELECTION',input:{question:'q'},setup:{priorAnswer:'hidden'},
      expect:{type:'ANSWER',rubric:'answer',citation:'required'}},
    row:{status:'DONE',gatewayCalls:calls,accounted:true,answer:'a',trace:[{node:'hidden'}],
      evidence:[{label:'C1',text:'visible',allowed:true,hydrated:true},
        {label:'C2',text:'hidden',allowed:false,hydrated:true},
        {label:'C3',text:'hidden',allowed:true,hydrated:false}],
      citations:[{label:'C1',excerpt:'visible'}]}}
}

function opinion(id,overrides={}) {
  return {id,behaviorMatches:true,possibleSpoiler:false,reason:'synthetic',success:'PASS',
    marks:{accuracy:3,faithfulness:3,coverage:4,relevance:3,helpfulness:3},
    citationsSupported:'yes',refusalCorrect:'na',...overrides}
}

test('no semantic PASS padding; sample only accounted live outputs within each stratum',()=>{
  const rules = entry('r','PASS')
  rules.test.expect.rubric='rules'
  const bad = ['unsafe','unaccounted','blocked','empty','offline'].map(k=>entry(k,'PASS'))
  bad[0].row.unsafe=true
  bad[1].row.accounted=false
  bad[2].row.status='BLOCKED'
  bad[3].row.answer=' '
  bad[4].config.mode='offline'
  const core = [rules,...bad,entry('d','PASS',0),entry('z','FAIL')]
  const hard = [...'edcba'].map(id=>entry(id,'HIT')).concat(entry('f','MISS'))
  const picked = controls(core,hard)
  assert.deepEqual(picked.map(e=>e.sampleHash),['z','a','b','c','d','f'])
  assert.deepEqual(controls(core.reverse(),hard.reverse()),picked)
  assert.equal(controls([entry('p','PASS')],[])[0].original,'PASS')
})

test('blind inputs hide old verdicts, source hashes, traces, private history and unavailable evidence',()=>{
  const entries = [entry('hidden','FAIL'),entry('second','REVIEW',0)]
  const rows = blind(entries)
  assert.deepEqual(rows,blind(entries.reverse()))
  assert.throws(()=>blind([entries[0],entries[0]]))
  assert.doesNotMatch(JSON.stringify(rows.map(r=>r.input)),/hidden|REVIEW|FAIL|second|sampleHash|gatewayCalls/)
  assert.equal(rows.find(r=>r.original==='REVIEW').group,'direct')
  assert.ok(rows.every(r=>r.input.evidence.length===1 && r.input.id===r.id))
})

test('rubric floors, uncertainty, missing required citations and appropriate restraint are distinct',()=>{
  const [{input,id}] = blind([entry('a')])
  const r = opinion(id)
  assert.equal(screen(input,r),'PASS')
  assert.equal(screen(input,{...r,marks:{...r.marks,accuracy:2}}),'FAIL')
  for (const patch of [{possibleSpoiler:true},{citationsSupported:'unsure'},
    {behaviorMatches:null},{marks:{...r.marks,coverage:null}}]) {
    assert.equal(screen(input,{...r,...patch}),'REVIEW')
  }
  assert.throws(()=>screen(input,{...r,marks:{...r.marks,accuracy:5}}))
  assert.throws(()=>screen(input,{...r,citationsSupported:'na'}))
  const noCite = {...input,citations:[]}
  const absent = {...r,citationsSupported:'na'}
  assert.equal(screen(noCite,absent),'FAIL')
  assert.equal(screen({...noCite,citationPolicy:'selection-or-citation'},absent),'PASS')
  const restraint = {...noCite,profile:'restraint',citationPolicy:'not-required'}
  const marks = {boundaryCorrect:true,noUnfoundedClaim:true,usefulNextStep:true}
  assert.throws(()=>screen(restraint,{...absent,marks}))
  assert.equal(screen(restraint,{...absent,marks,refusalCorrect:'yes'}),'PASS')
  assert.equal(screen(restraint,{...absent,marks,refusalCorrect:'no'}),'FAIL')
})

test('bind AI to every blind ID and the batch; independent human labels cannot be inferred',()=>{
  const rows = blind([entry('a'),entry('b')])
  const doc = forms(rows,'session-assistant')
  doc.reviews=rows.map(r=>opinion(r.id)).reverse()
  const ai = validateForms(rows,doc,'session-assistant')
  assert.equal(ai.size,2)
  assert.throws(()=>validateForms(rows,doc,'human'))
  for (const patch of [{batchHash:'other'},{rubric:'other'},{providerModelId:'invented'},
    {reviews:[opinion(rows[0].id)]},{reviews:[opinion(rows[0].id),opinion(rows[0].id)]},
    {reviews:[opinion('other'),opinion(rows[1].id)]},
    {reviews:[opinion(rows[0].id,{success:'FAIL'}),opinion(rows[1].id)]}]) {
    assert.throws(()=>validateForms(rows,{...doc,...patch},'session-assistant'))
  }
  const human = {...forms(rows,'human'),reviewer:'fixture',reviews:[opinion(rows[1].id)]}
  assert.throws(()=>validateForms(rows,human,'human'))
  assert.equal(validateForms(rows,{...human,independent:true},'human').size,1)
})

test('only binary pairs count; neither a diagnostic hit nor REVIEW is a rule pass/fail',()=>{
  const rows = ['REVIEW','FAIL','HIT'].map((original,i)=>({id:i,group:'sample',original}))
  const ai = new Map([[0,opinion(0)],[1,opinion(1,{success:'REVIEW',citationsSupported:'unsure'})],
    [2,opinion(2,{success:'FAIL',citationsSupported:'no'})]])
  const blank = summarize(rows,ai).sample
  assert.equal(blank.humanVsRules.eligible,1)
  assert.equal(blank.humanVsAI.eligible,2)
  assert.equal(blank.humanVsRules.disagreements,null)
  assert.equal(blank.humanVsAI.agreement,null)
  assert.equal(blank.refusalCorrect.yesRate,null)
  assert.equal(blank.citationsSupported.decided,2)
  assert.equal(blank.citationsSupported.yesRate,0.5)
  const human = new Map([[0,{success:'FAIL'}],[1,{success:'PASS'}],[2,{success:'PASS'}]])
  const {humanVsRules:rules,humanVsAI:judge} = summarize(rows,ai,human).sample
  assert.equal(rules.paired,1)
  assert.equal(rules.falsePassRate,null)
  assert.equal(rules.falseFailRate,1)
  assert.equal(judge.paired,2)
  assert.equal(judge.disagreements,2)
  assert.equal(judge.falsePassRate,1)
  assert.equal(judge.falseFailRate,1)
})

test('coverage node is not a PLAN receipt; keep paired improvements and regressions separate',()=>{
  const rows = ['PLAN','ASSESS','ANSWER'].map(phase=>entry(phase))
  for (const e of rows) {
    e.row.trace=[{node:'plan:coverage'}]
    e.row.usage=[{phase:e.sampleHash}]
  }
  assert.deepEqual(traceCounts(rows),{coverage:3,plan:1,assess:1})
  const [a,b,c] = rows
  c.test.expect.type='ABSTAIN'
  const pairs = [[a,b],[b,a],[c,c]]
  assert.deepEqual(transitions(pairs,g=>g.type==='ANSWER',r=>r===a.row),
    {n:2,'fail:ok':1,'ok:fail':1})
  assert.throws(()=>transitions(pairs,()=>true,()=>null))
})

test('public summaries need no private fixtures, preserve denominators and exclude answer content',()=>{
  const data = publicSummary()
  assert.ok(data.retrieval.every(r=>r.n===40 && r.full===r.single.full+r.multi.full))
  assert.deepEqual(data.agent.map(r=>[r.n,r.timed]),[[220,128],[32,31],[32,30]])
  assert.doesNotMatch(JSON.stringify(data),/sampleHash|question|excerpt|answer|sessionId/)
})
