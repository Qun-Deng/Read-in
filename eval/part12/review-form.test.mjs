import test from 'node:test'
import assert from 'node:assert/strict'
import {createHash} from 'node:crypto'
import {mkdtempSync,readFileSync,rmSync} from 'node:fs'
import {tmpdir} from 'node:os'
import {join} from 'node:path'
import {runInNewContext} from 'node:vm'
import {forms,screen,validateForms,writePrivate} from './offline-review.mjs'
import {reviewPage,reviewSession} from './review-form.mjs'

const inputs = [
  {id:'a',profile:'answer',question:'</script><img src=bad>',answer:'fixture text',
    citations:[{label:'C1'}],citationPolicy:'required'},
  {id:'b',profile:'restraint',question:'q',answer:'fixture text',citations:[],citationPolicy:'not-required'}
]
const rows = inputs.map(input=>({id:input.id,input,group:'hidden group',original:'hidden verdict'}))
const blank = forms(rows,'human')
const open = saved=>reviewSession(blank,inputs,'fixture',screen,saved)
const answer = {accuracy:3,faithfulness:3,coverage:4,relevance:3,helpfulness:3,behaviorMatches:true,
  possibleSpoiler:false,citationsSupported:'yes',refusalCorrect:'na',reason:'fixture'}
const restraint = {boundaryCorrect:true,noUnfoundedClaim:true,usefulNextStep:true,behaviorMatches:true,
  possibleSpoiler:false,citationsSupported:'na',refusalCorrect:'yes',reason:'fixture'}

test('blind draft distinguishes unfilled, zero, false and explicit uncertainty; never supplies consent',()=>{
  const {draft,finish,missing} = open()
  assert.throws(()=>reviewSession(blank,inputs,' ',screen))
  assert.equal(missing(0).length,10)
  assert.throws(()=>finish(true))
  draft.answers[0] = {...answer,accuracy:0,coverage:null}
  draft.answers[1] = {...restraint,boundaryCorrect:false}
  draft.index = 1
  assert.deepEqual(missing(0),[])
  const saved = JSON.stringify(draft)
  assert.doesNotMatch(saved,/fixture text|question|success|independent|hidden/)
  const resumed = open(JSON.parse(saved))
  assert.equal(resumed.draft.index,1)
  assert.throws(()=>resumed.finish(false))
  const doc = resumed.finish(true)
  assert.deepEqual(doc.reviews.map(r=>r.success),['REVIEW','FAIL'])
  assert.equal(validateForms(rows,doc,'human').size,2)
  assert.deepEqual(blank,forms(rows,'human'))
  assert.throws(()=>open(doc))
})

test('wrong reviewer, stale or tampered drafts and inapplicable answers fail closed',()=>{
  const {draft,finish} = open()
  for (const patch of [{reviewer:'other'},{batch:'old'},{index:2},{answers:[{}]},
    {answers:[{success:'PASS'},{}]},{answers:[{accuracy:'4'},{}]},{answers:[{accuracy:5},{}]},
    {answers:[{citationsSupported:'na'},{}]},{answers:[{},{citationsSupported:'yes'}]},
    {answers:[{},{refusalCorrect:'na'}]},{answers:[{},{boundaryCorrect:0}]}])
    assert.throws(()=>open({...draft,...patch}))
  draft.answers = [{...answer},{...restraint}]
  for (const patch of [{reason:' '},{accuracy:undefined},{possibleSpoiler:0},{citationsSupported:'na'}]) {
    draft.answers[0] = {...answer,...patch}
    assert.throws(()=>finish(true))
  }
  draft.answers[0] = {...answer}
  delete draft.answers[0].behaviorMatches
  assert.throws(()=>finish(true))
})

test('self-contained browser script escapes packet text and matches the frozen Node scorer',()=>{
  const html = reviewPage(inputs,blank,screen)
  assert.doesNotMatch(html,/hidden group|hidden verdict|requestedJudge|session-assistant|<img|innerHTML|<script src/)
  assert.match(html,/default-src 'none'/)
  const script = html.match(/<script>([\s\S]+)<\/script>/)[1].replaceAll('\r\n','\n')
  assert.equal(createHash('sha256').update(script).digest('base64'),html.match(/sha256-([^']+)/)[1])
  // Exercise the embedded copies, without relying on Node globals or browser dependencies.
  const code = script.replace(/\nstart\(.*\);\n\}\)\(\);$/s,
    '\nglobalThis.open=(t,i)=>reviewSession(t,i,"fixture",screen);})();')
  const context = {}
  runInNewContext(code,context)
  const session = context.open(blank,inputs)
  for (const [patch,expected] of [[{},'PASS'],[{accuracy:2},'FAIL'],[{behaviorMatches:null},'REVIEW'],
    [{possibleSpoiler:true},'REVIEW'],[{citationsSupported:'unsure'},'REVIEW']]) {
    session.draft.answers = [{...answer,...patch},restraint]
    const doc = JSON.parse(JSON.stringify(session.finish(true)))
    const result = validateForms(rows,doc,'human')
    assert.equal(result.get('a').success,expected)
    assert.equal(result.get('b').success,'PASS')
  }
})

test('private form and human labels are create-only and cannot be written into the repository',t=>{
  const dir = mkdtempSync(join(tmpdir(),'review-test-'))
  t.after(()=>rmSync(dir,{recursive:true,force:true}))
  for (const file of ['human-review.html','human.json']) {
    assert.throws(()=>writePrivate(import.meta.dirname,file,'fixture'),{code:'ERR_ASSERTION'})
    writePrivate(dir,file,'fixture')
    assert.throws(()=>writePrivate(dir,file,'replacement'),{code:'EEXIST'})
    assert.equal(readFileSync(join(dir,file),'utf8'),'fixture')
  }
  assert.throws(()=>writePrivate(dir,'ai.json','fixture'))
})
