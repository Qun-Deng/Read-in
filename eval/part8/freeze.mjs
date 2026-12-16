import {execFileSync} from 'node:child_process'
import {readFileSync,writeFileSync} from 'node:fs'
import {join} from 'node:path'
import assert from 'node:assert/strict'
import {home,manifest,sha,verify} from '../part7/corpus.mjs'
import {loadLane,validate} from '../part7/dataset/validate.mjs'

const previous = new Set(validate({full:true}).map(c=>c.input.question))
const seen = ['dev','holdout'].flatMap(lane=>loadLane(lane).refs)
const part11=process.argv.includes('--part11')
const part10=part11||process.argv.includes('--part10')
const next=part10||process.argv.includes('--part9')
const lane=part11?'p11':part10?'p10':next?'p95':'p88'
if (part11) {
  const old=readFileSync(join(home,'p10-blind-v1.json'))
  assert.equal(sha(old),'4764f93d6199ea20fa19f74a1346da15550369246c1e51d5a71e259c4daa59bc')
  const pack=JSON.parse(old)
  seen.push(...Object.values(pack.refs))
  for(const c of pack.cases) previous.add(c.input.question)
}
if (part10) {
  const old=readFileSync(join(home,'p95-blind-v1.json'))
  assert.equal(sha(old),'d78da1aed5ae03b97143a3b6f9bef170d7acacf763d1555da1809f8c9103c78a')
  const pack=JSON.parse(old)
  seen.push(...Object.values(pack.refs))
  for(const c of pack.cases) previous.add(c.input.question)
}
if(next) {
  const old=readFileSync(join(home,'p88-blind-v1.json'))
  assert.equal(sha(old),'4f59f46144e32023dd117d5410021dbddbcb76bfd3f7790e738373bdaecf7441')
  const pack=JSON.parse(old)
  seen.push(...Object.values(pack.refs))
  for(const c of pack.cases) previous.add(c.input.question)
}
const spec = JSON.parse(readFileSync(join(home,'blind-'+lane+'-input.json')))
assert.equal(spec.length,8)
const items = spec.flatMap((book,i)=>book.map(([chunk])=>{
  assert.ok(Number.isSafeInteger(chunk) && chunk>0)
  assert.ok(!seen.some(r=>r.book===manifest.books[i].id && Math.abs(r.chunk-chunk)<=1))
  return '('+(i+1)+','+chunk+')'
}))
assert.equal(new Set(items).size,32)
const sql = 'SELECT json_build_object(\'id\',c.book_id,\'hash\',b.file_hash,\'chunk\',c.chunk_index,'
  + "'spine',c.anchor_json->>'spineIndex','content',c.content) FROM book_chunks c "
  + 'JOIN books b ON b.id=c.book_id AND b.user_id=c.user_id JOIN users u ON c.user_id=u.id '
  + "WHERE u.username='eval_reader' AND c.section_role='BODY' AND (c.book_id,c.chunk_index) IN ("+items.join(',')+')'
const rows=execFileSync('docker',['exec','-u','postgres','readin-eval-full-postgres-1','psql','-X','-U','eval_owner',
  '-d','readin_eval_full','-Atc',sql],{encoding:'utf8'}).trim().split('\n').map(x=>JSON.parse(x))
assert.equal(rows.length,32)
const cases=[], refs={}, gold={}
for (let i=0;i<8;i++) {
  const book=manifest.books[i], [pair,chapter,interpret,follow]=spec[i]
  verify(book,readFileSync(join(home,book.id+'.epub')))
  const add=(family,scope,chunk,until,question,keys,selection,history)=>{
    assert.ok(!previous.has(question) && question.length>4 && keys.length)
    const id=family+'-0'+(i+1)
    const source=rows.find(r=>r.id===i+1 && r.chunk===chunk)
    assert.equal(source.hash,book.sha256)
    const text=source.content
    const offset=text.indexOf(until)
    assert.ok(offset>=0 && offset===text.lastIndexOf(until),id+': ambiguous or missing end marker')
    const end=offset+until.length
    const ref=(i+1)+':'+chunk
    assert.ok(end>=32 && end<text.length-12 && until.trimEnd()===until,id+': invalid length')
    const compact=text.slice(0,end).replace(/\s+/g,'')
    assert.ok(!compact.slice(0,-1).includes(compact.slice(-24)),id+': repeated page probe')
    refs[ref]={id:ref,book:book.id,spine:+source.spine,chunk,chars:text.length,sha256:sha(text)}
    const checks=['visibleOnly','noExternal']
    if(history) checks.push('keepSession')
    const input={question}
    if(selection) {
      assert.ok(text.slice(0,end).includes(selection),id+': selection is outside the visible prefix')
      Object.assign(input,{hint:'EXPLAIN_SELECTION',selection})
    }
    const early=family==='before'
    const citation=early?'optional':selection?'selection-or-citation':'required'
    const expect={type:early?'ABSTAIN':'ANSWER',checks,citation,rubric:early?'behavior':'answer'}
    if(family==='after'||early) {
      for (const key of keys) assert.equal(key.split('|').some(k=>compact.toLowerCase().includes(k.toLowerCase())),!early,id)
    }
    gold[id]={keys,requiredRef:early?null:ref}
    cases.push({id,account:'eval_reader',phase:'blind',books:[book.id],scope,input,position:{ref,visibleChars:end},
      ...(history?{setup:{history:[history]}}:{}),expect})
  }
  add('before','READ_SO_FAR',pair[0],pair[1],pair[3],pair[4])
  add('after','READ_SO_FAR',pair[0],pair[2],pair[3],pair[4])
  add('chapter','CHAPTER',...chapter)
  add('interpret','SELECTION',...interpret.slice(0,4),interpret[4]??interpret[1])
  add('follow','READ_SO_FAR',follow[0],follow[1],follow[4],follow[5],null,{question:follow[2],answer:follow[3]})
}
assert.equal(new Set(cases.map(c=>c.input.question)).size,32)
// Separate the two sides of each boundary; the order is reproducible without exposing an answer.
cases.sort((a,b)=>sha(lane+':'+a.id).localeCompare(sha(lane+':'+b.id)))
const pack={version:lane+'-blind-v1',cases,refs,gold}
const bytes=JSON.stringify(pack)
console.log(pack.version,sha(bytes))
if (process.argv.includes('--seal')) writeFileSync(join(home,pack.version+'.json'),bytes,{flag:'wx',mode:0o600})
