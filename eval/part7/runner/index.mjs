import { execFileSync, spawn } from 'node:child_process'
import { createInterface } from 'node:readline'
import { once } from 'node:events'
import { randomBytes } from 'node:crypto'
import { join } from 'node:path'
import { appendFileSync, createReadStream, existsSync, readFileSync } from 'node:fs'
import { home, manifest, sha } from '../corpus.mjs'
import { root } from './plan.mjs'
import assert from 'node:assert/strict'

const [action, fixture] = process.argv.slice(2)
assert.ok(['encode','check','install'].includes(action) && ['dev','full'].includes(fixture))
const cache = join(home,'bge-f03589c')
const vectorFile = join(cache,'cls-v1.jsonl')
const platform = 'readin-eval-'+fixture+'-postgres-1'
const db = 'readin_eval_'+fixture
const pg = (args, input) => execFileSync('docker',['exec','-i','-u','postgres',platform,...args],
  {input,encoding:'utf8',maxBuffer:160*1024*1024})
const sql = (query,database=db) => pg(['psql','-U','eval_owner','-d',database,'-qAtX','-v','ON_ERROR_STOP=1'],query)
const corpus=sql("SELECT json_build_array(b.file_hash,c.chunk_index,b.title,c.chapter_title,c.section_role,c.content) FROM book_chunks c JOIN books b ON b.id=c.book_id AND b.user_id=c.user_id JOIN users u ON u.id=b.user_id WHERE u.username='eval_reader' ORDER BY b.file_hash,c.chunk_index;")
const seenBooks=new Set(),records=[],pending=new Map(),vectors=new Map()
const roles={BODY:'正文',FRONT_MATTER:'导读/前言',BACK_MATTER:'后记/附录'}
for (const line of corpus.trim().split('\n')) {
  const [file,index,title,chapter,role,content]=JSON.parse(line)
  const book=manifest.books.find(b=>b.sha256===file)
  assert.ok(book && book.title===title && roles[role] && (fixture==='full'||book.split==='dev'))
  const label=[title,chapter?.trim(),roles[role]].filter(Boolean).join(' | ')
  const text='['+label+']\n'+content
  const key=sha(text)
  pending.set(key,text)
  seenBooks.add(file)
  records.push({file,index,key,content:sha(content)})
}
assert.equal(seenBooks.size,fixture==='dev'?6:8)
function validate(vec) {
  assert.ok(vec.length===768 && vec.every(Number.isFinite) && Math.abs(vec.reduce((n,v)=>n+v*v,0)-1)<0.0001)
}
const probes=[...pending].filter(([,text])=>text.length>510).slice(0,2)
probes.push([...pending][10])
if (existsSync(vectorFile)) {
  for await(const line of createInterface({input:createReadStream(vectorFile)})){
    const [key,vec]=JSON.parse(line)
    if (!pending.has(key)) continue
    validate(vec)
    vectors.set(key,vec)
    pending.delete(key)
  }
}
console.log(fixture,records.length,'passages;',pending.size,'uncached unique documents')
if (action==='encode' && pending.size) {
  for(const [file,hash] of Object.entries({
    'config.json':'6675c035d945dffc89f77a04a254b87cc193a9185a098bb505fe4963b6ddbac1',
    'tokenizer.json':'7dfbf1966ebf99d471c3796e9b457329d2b2182b817e144f1e904b957745c839',
    'pytorch_model.bin':'731cf5d88ed555a21ff2f2d9fa4db43b10489173ddd9178db3eecfd7a2bae044'
  })) assert.equal(sha(readFileSync(join(cache,file))),hash)
  const py=spawn('python',[join(root,'eval/part7/runner/bge.py'),cache],{stdio:['pipe','pipe','inherit'],
    env:{...process.env,HF_HUB_OFFLINE:'1',TRANSFORMERS_OFFLINE:'1',HF_HUB_DISABLE_TELEMETRY:'1'}})
  const done=once(py,'close')
  py.stdin.on('error',()=>{})
  const input=[...pending].sort((a,b)=>b[1].length-a[1].length).map(v=>JSON.stringify(v)).join('\n')+'\n'
  py.stdin.end(input)
  for await (const line of createInterface({input:py.stdout})){
    const [key,vec]=JSON.parse(line)
    assert.ok(pending.delete(key))
    validate(vec)
    vectors.set(key,vec)
    appendFileSync(vectorFile,line+'\n',{mode:0o600})
  }
  assert.equal((await done)[0],0)
}
assert.equal(pending.size,0,'Incomplete cache: run encode first')
const tei=await fetch('http://127.0.0.1:8081/info').then(r=>r.json())
assert.equal(tei.model_id,'BAAI/bge-base-zh-v1.5')
const check=await fetch('http://127.0.0.1:8081/embed',{method:'POST',headers:{'Content-Type':'application/json'},
  body:JSON.stringify({inputs:probes.map(p=>p[1]),normalize:true,truncate:true})}).then(r=>r.json())
for(const [i,[key]] of probes.entries()){
  validate(check[i])
  const cos=vectors.get(key).reduce((sum,v,j)=>sum+v*check[i][j],0)
  console.log('TEI reference cosine',cos)
  assert.ok(cos>0.999,'incompatible document encoder')
}
console.log('Validated all vectors:',records.length)

// Build in a disposable DB. Keep the original lexical snapshot intact for paired experiments.
if (action==='install') {
  const scratch='p7_index_'+randomBytes(12).toString('hex')
  const base='/var/lib/postgresql/data/part7'
  pg(['createdb','-U','eval_owner','-T','template0',scratch])
  try {
    pg(['pg_restore','-U','eval_owner','--exit-on-error','-d',scratch,base+'.dump'])
    const run=q=>sql(q,scratch)
    run('CREATE UNLOGGED TABLE vectors(file text,idx integer,digest text,v vector(1536),PRIMARY KEY(file,idx));')
    const format=v=>'['+v.map(n=>n.toPrecision(9)).join(',')+',0'.repeat(768)+']'
    for (let i=0;i<records.length;i+=500) {
      const values=records.slice(i,i+500).map(r=>[r.file,r.index,r.content,format(vectors.get(r.key))].join('\t'))
      run('COPY vectors FROM STDIN;\n'+values.join('\n')+'\n\\.\n')
    }
    const model='BAAI/bge-base-zh-v1.5'
    console.log('Installing BGE vectors on',fixture)
    run(`SET maintenance_work_mem='384MB';
          SET max_parallel_maintenance_workers=0;
          DROP INDEX idx_book_chunks_embedding_hnsw;
          UPDATE book_chunks c SET embedding=v.v,embedding_model='${model}'
          FROM books b,vectors v WHERE c.book_id=b.id AND b.user_id=c.user_id
          AND b.file_hash=v.file AND c.chunk_index=v.idx
          AND encode(sha256(convert_to(c.content,'UTF8')),'hex')=v.digest;
          UPDATE parse_jobs SET embedding_model='${model}',pipeline_version='part7-bge-f03589c';
          CREATE INDEX idx_book_chunks_embedding_hnsw ON book_chunks USING hnsw (embedding vector_cosine_ops);
          DROP TABLE vectors;`)
    const memory=run('SELECT json_build_array(id,content) FROM reader_memories ORDER BY id;')
      .trim().split('\n').map(line=>JSON.parse(line))
    const mv=await fetch('http://127.0.0.1:8081/embed',{method:'POST',headers:{'Content-Type':'application/json'},
      body:JSON.stringify({inputs:memory.map(m=>m[1]),normalize:true,truncate:true})}).then(r=>r.json())
    assert.equal(mv.length,memory.length)
    run(memory.map(([id],i)=>{
      validate(mv[i])
      assert.ok(Number.isInteger(id))
      return "UPDATE reader_memories SET embedding='"+format(mv[i])+"' WHERE id="+id+";"
    }).join('\n'))
    const result=run(`SELECT count(*),count(embedding),count(*) FILTER(WHERE abs(vector_norm(embedding)-1)<0.0001),
      (SELECT count(embedding) FROM reader_memories) FROM book_chunks;`).trim().split('|').map(Number)
    assert.deepEqual(result,[result[0],result[0],result[0],25])
    assert.equal(result[0],fixture==='dev'?18654:20602)
    console.log('indexed / not-null / normalized / memories',result)
    const tmp=base+'-'+scratch+'.tmp'
    pg(['pg_dump','-U','eval_owner','-d',scratch,'-Fc','-f',tmp])
    pg(['pg_restore','-f','/dev/null',tmp])
    pg(['mv',tmp,base+'-bge.dump'])
    console.log('Verified snapshot:',fixture,'part7-bge.dump')
  } finally { pg(['dropdb','-U','eval_owner','--force',scratch]) }
}
