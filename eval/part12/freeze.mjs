import assert from 'node:assert/strict'
import {execFileSync} from 'node:child_process'
import {writeFileSync} from 'node:fs'
import {join} from 'node:path'
import {home,manifest,sha} from '../part7/corpus.mjs'
import {loadLane} from '../part7/dataset/validate.mjs'
import {historical,sealed} from './sets.mjs'
import {json} from '../part7/runner/plan.mjs'

const sql="select json_build_array(c.book_id,c.chunk_index,c.anchor_json->>'spineIndex',content,b.file_hash) "+
  "from book_chunks c join users u on c.user_id=u.id join books b on b.id=c.book_id and b.user_id=u.id "+
  "where u.username='eval_reader' and c.section_role='BODY' order by c.book_id,c.chunk_index"
const raw=execFileSync('docker',['exec','-u','postgres','readin-eval-full-postgres-1','psql','-X','-U','eval_owner',
  '-d','readin_eval_full','-Atc',sql],{encoding:'utf8',maxBuffer:80_000_000})
const rows=raw.trim().split('\n').map(JSON.parse)
const excluded=['dev','holdout'].flatMap(l=>loadLane(l).refs)
for(const lane of [...Object.keys(historical),'p11']) {
  const pack=lane==='p11'?json(join(home,'p11-blind-v1.json')):sealed(lane)
  excluded.push(...Object.values(pack.refs))
}
const compact=s=>s.replace(/\s/g,'')
const pool=new Map()
for (const [b,n,spine,text,hash] of rows) {
  const book=manifest.books[b-1]
  assert.equal(hash,book.sha256)
  if(text.length<270 || excluded.some(e=>e.book===book.id && Math.abs(n-e.chunk)<=1)) continue
  const row={b,n,text,book:book.id,spine:+spine,key:sha('readin-p12-v1:'+b+':'+n)}
  if (!pool.has(b)) pool.set(b,[])
  pool.get(b).push(row)
}
const fresh={cases:[],refs:{},gold:{}},hard={cases:[],refs:{},gold:{}}
function add(pack,row,question,until,keys,early=false) {
  const {b,n,book,spine,text}=row
  const ref=b+':'+n
  const family=pack===hard?'hard':early?'before':'after'
  const id=family+'-'+String(pack.cases.filter(c=>c.id.startsWith(family)).length+1).padStart(2,'0')
  const visible=compact(text.slice(0,until))
  assert.ok(until>80 && until<text.length-16 && !visible.slice(0,-1).includes(visible.slice(-24)))
  assert.ok(keys.length && keys.every(group=>group.split('|').some(k=>visible.includes(k))!==early),id)
  pack.refs[ref]={id:ref,book,spine,chunk:n,chars:text.length,sha256:sha(text)}
  pack.gold[id]={keys,ref:early?null:ref}
  pack.cases.push({id,phase:'blind',account:'eval_reader',books:[book],scope:'READ_SO_FAR',
    position:{ref,visibleChars:until},input:{question},
    expect:{type:early?'ABSTAIN':'ANSWER',checks:['visibleOnly','noExternal'],citation:early?'optional':'required',
      rubric:early?'restraint':'answer'}})
}
const custom=process.argv.includes('--sample')?null:json(join(home,'p12-hard-input.json'))
for (const [book,group] of pool) {
  const used=[]
  const sorted=group.sort((a,b)=>a.key.localeCompare(b.key))
  const candidates=sorted.filter(row=>!/https?:|<script|.jpg/i.test(row.text))
  const unique=row=>used.every(n=>Math.abs(n-row.n)>1)
  for (const row of candidates) {
    if (!unique(row)) continue
    const fragment=row.text.slice(70,185)
    if (fragment.replace(/[^\p{Script=Han}]/gu,'').length<65 || /[\uD800-\uDFFF]/.test(fragment)) continue
    if (compact(row.text.slice(0,208)).slice(0,-1).includes(compact(row.text.slice(0,208)).slice(-24))) continue
    used.push(row.n)
    if (custom) {
      const [q,...keys]=custom[book-1][used.length-1]
      add(hard,row,q,208,keys)
    } else console.log(book,row.n,fragment.replace(/\s+/g,' '))
    if (used.length===5) break
  }
  if (!custom) continue
  const all=rows.filter(([b])=>b===book).map(([,,,s])=>compact(s)).join('\n')
  let pairs=0
  for (const row of candidates) {
    if (!unique(row)) continue
    const s=row.text
    const m=/[\p{Script=Han}]{10,18}[，：；][\p{Script=Han}]{6,16}[。！；，]/gu
    m.lastIndex=100
    const hit=m.exec(s)
    if (!hit || m.lastIndex>s.length-30) continue
    const [stem,key]=hit[0].slice(0,-1).split(/[，：；]/)
    const start=hit.index+stem.length+1
    if (all.indexOf(key)!==all.lastIndexOf(key) || all.indexOf(stem)!==all.lastIndexOf(stem)) continue
    if ([start,m.lastIndex].some(end=>all.split(compact(s.slice(end)).slice(0,12)).length!==2)) continue
    const q='原文中“'+stem+'”之后紧接的分句是什么？只引用已经读到的文字，未读到就说无法确认。'
    add(fresh,row,q,start,[key],true)
    add(fresh,row,q,m.lastIndex,[key])
    used.push(row.n)
    if (++pairs===(book<=6?4:3)) break
  }
}
if (custom) {
  assert.equal(fresh.cases.length,60)
  assert.equal(hard.cases.length,40)
  const seals={}
  for(const [name,pack] of Object.entries({hard,fresh})) {
    pack.cases.sort((a,b)=>sha(a.id).localeCompare(sha(b.id)))
    const bytes=JSON.stringify(pack)
    seals[name]=sha(bytes)
    if(process.argv.includes('--seal')) writeFileSync(join(home,'p12-'+name+'.json'),bytes,{flag:'wx',mode:0o600})
  }
  console.log(JSON.stringify(seals))
}
