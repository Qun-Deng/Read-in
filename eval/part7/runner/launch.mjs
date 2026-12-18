import { randomBytes } from 'node:crypto'
import { spawn, execFileSync } from 'node:child_process'
import { existsSync, mkdirSync, readdirSync, writeFileSync, readFileSync, renameSync, rmSync } from 'node:fs'
import { join } from 'node:path'
import { once } from 'node:events'
import assert from 'node:assert/strict'
import { home } from '../corpus.mjs'
import { release } from '../dataset/validate.mjs'
import { safeName, runs, plan, fingerprint, tasks, ranking, root, json } from './plan.mjs'
import { policy, Allowance, bridge } from './provider.mjs'

export function write(path, data) {
  const tmp = path + '.new'
  writeFileSync(tmp, JSON.stringify(data, null, 2)+'\n', {mode:0o600,flush:true})
  renameSync(tmp,path)
}
export function attempts(dir) {
  if (!existsSync(dir)) return []
  return readdirSync(dir).filter(x=>/^attempt-\d{6}$/.test(x)).sort().map(x=>join(dir,x))
}
export function records(dir, id) {
  return attempts(dir).map(a=>join(a,id+'.json')).filter(existsSync).map(json)
}
export function pending(dir, cases, retry) {
  return cases.filter(c => {
    const last=records(dir,c.id).at(-1)
    if (last?.unsafe) throw new Error('Unsafe observation: stop and investigate '+c.id)
    return retry ? last && (last.status !== 'DONE' || Object.values(last.gates).includes(false))
      : !last || (last.browser && !last.browserVerified && last.status==='DONE')
  })
}

function database(fixture, name, create, bge=false) {
  assert.ok(/^p7_run_[0-9a-f]{24}$/.test(name) && ['dev','full'].includes(fixture))
  const pg=(...args)=>execFileSync('docker',['exec','-u','postgres',
    '-e','PGOPTIONS=-c maintenance_work_mem=384MB -c max_parallel_maintenance_workers=0',
    'readin-eval-'+fixture+'-postgres-1',...args],{stdio:'inherit'})
  if (!create) return pg('dropdb','-U','eval_owner','--force',name)
  // PGroonga has auxiliary files that PostgreSQL's CREATE DATABASE ... TEMPLATE can omit.
  pg('createdb','-U','eval_owner','-T','template0',name)
  try {
    pg('pg_restore','-U','eval_owner','--exit-on-error','-d',name,
      '/var/lib/postgresql/data/'+(bge?'part7-bge.dump':'part7.dump'))
  } catch (error) {
    pg('dropdb','-U','eval_owner','--force',name)
    throw error
  }
}

async function launch(batch, out, arm, cfg, proxy) {
  const db='p7_run_'+randomBytes(12).toString('hex')
  const access=join(home,batch.fixture,'access.json')
  const windows=process.platform==='win32'
  const env={...process.env}
  for (const key of Object.keys(env)) if (/^(READIN_|OPENAI|DEEPSEEK|CHAT_MODEL|EMBEDDING_|SPRING_|S3_|AWS_|POSTGRES_|JWT_|P7_|AI_|RABBITMQ_)/i.test(key)) delete env[key]
  Object.assign(env,{
    P7_OUTPUT:out,P7_ACCESS:access,P7_DB:db,P7_DB_PASSWORD:json(access).db,
    P7_BGE:String(cfg.index==='bge-f03589c'),P7_ABLATE:String(cfg.ablate),
    P7_FIXTURE:batch.fixture,P7_FLAGS:cfg.arms[arm].join(','),P7_MODE:cfg.mode,P7_MODEL:cfg.caps?.model ?? 'gpt-4o-mini',
    P7_BRIDGE:proxy?.url ?? '',P7_TOKEN:proxy?.token ?? '',
    EMBEDDING_BASE_URL:'http://127.0.0.1:1',OPENAI_BASE_URL:'http://127.0.0.1:1',OPENAI_API_KEY:'disabled',
    RABBITMQ_PORT:'1',S3_ENDPOINT:'http://127.0.0.1:1'
  })
  database(batch.fixture,db,true,cfg.index==='bge-f03589c')
  try {
    const child=spawn(windows?'cmd.exe':'./mvnw',[
      ...(windows?['/d','/c','mvnw.cmd']:[]),'-o','-q','-Dtest=Part7RunIT','-Dpart7.run=true','test'
    ],{cwd:join(root,'backend'),windowsHide:true,env,stdio:['ignore','pipe','pipe']})
    const redact = chunk => {
      for (const line of String(chunk).split(/\r?\n/)) {
        if (/^part7 [a-z]+-\d\d /.test(line)) console.log(arm,line)
        if (/^\[ERROR\].*(COMPILATION|Part7\w+\.java|Tests run:)/.test(line)) console.error(line.slice(0,300))
      }
      if (proxy?.exhausted()) writeFileSync(join(out,'stop'),'budget')
    }
    child.stdout.on('data',redact)
    child.stderr.on('data',redact)
    const cancel=()=>{writeFileSync(join(out,'stop'),'interrupted')}
    process.on('SIGINT',cancel)
    try {
      const [code]=await once(child,'exit')
      assert.equal(code,0,'Maven harness failed; inspect local backend/target/surefire-reports')
    } finally {process.off('SIGINT',cancel)}
  } finally {database(batch.fixture,db,false)}
}

export async function run(name, options) {
  const batch=await plan(options)
  return runPrepared(name,options,batch,release.version)
}

// Independent sealed sets reuse exactly the same sandbox, provider and stop conditions.
export async function runPrepared(name, options, batch, version) {
  const dir=join(runs,safeName(name))
  assert.ok(version && batch.cases.length && batch.cases.every(c=>/^[a-z]+-[0-9]{2}$/.test(c.id)))
  assert.equal(new Set(batch.cases.map(c=>c.id)).size,batch.cases.length)
  const live=options.live ? policy(options) : null
  const arms=options.arms ?? 'B'
  assert.ok(['A','B','AB'].includes(arms))
  const feature=options.feature ?? 'entity-recall'
  assert.ok(tasks.includes(feature))
  if (feature==='hybrid-bigrams') assert.ok(options.bge && !options.ablate,'hybrid-bigrams requires --bge without --ablate')
  if(ranking.includes(feature)) assert.ok(options.bge && !options.ablate,'ranking requires --bge without --ablate')
  if(feature.endsWith('-encoder')) assert.ok(!live && options.family==='retrieval','local retrieval only')
  const base=tasks.filter(t=>t!==feature && !t.endsWith('-bigrams') && !ranking.includes(t))
  if (ranking.includes(feature) && feature!=='multi-stage') base.push('multi-stage')
  if (['child-windows','cross-encoder','child-encoder'].includes(feature)) base.push('multi-query')
  if (feature==='child-encoder') base.push('child-windows')
  if (options.part12) {
    assert.ok(options.bge && feature==='multi-query' && !options.ablate)
    base.push(options.rebuild ? 'query-frame' : 'evidence-plan','parent-context','independent-needs')
    if (options.encoder) base.push('child-windows','local-ranker')
  }
  const config={release:version,mode:live?'live':'offline',caps:live?.caps ?? null,fixture:batch.fixture,feature,
    index:options.bge?'bge-f03589c':'lexical-only',ablate:!!options.ablate,
    arms:Object.fromEntries([...arms].map(arm=>[arm,arm==='B'?[...base,feature]:base])),
    ids:batch.cases.map(c=>c.id)}
  const hash=fingerprint(config)
  mkdirSync(dir,{recursive:true,mode:0o700})
  const lock=join(dir,'running')
  writeFileSync(lock,String(process.pid),{flag:'wx',mode:0o600})
  let proxy
  try {
    const meta=join(dir,'config.json')
    if (options.resume || options['retry-failed']) {
      assert.equal(json(meta).hash,hash,'run config/code mismatch; start a new run')
    } else {
      assert.ok(!existsSync(meta),'existing run: use --resume or a new name')
      write(meta,{hash,config,started:new Date().toISOString()})
    }
    if (live) proxy=await bridge(live,new Allowance(dir,live.caps))
    for (const arm of arms) {
      const path=join(dir,arm)
      if (batch.cases.some(c=>records(path,c.id).at(-1)?.unsafe)) throw new Error('Safety stop: review the prior run')
    }
    for (const arm of arms) {
      const armDir=join(dir,arm)
      mkdirSync(armDir,{recursive:true})
      const cases=pending(armDir,batch.cases,options['retry-failed'])
      if (!cases.length) continue
      const out=join(armDir,'attempt-'+String(attempts(armDir).length+1).padStart(6,'0'))
      mkdirSync(out)
      write(join(out,'plan.json'),{...batch,cases})
      await launch(batch,out,arm,config,proxy)
      if (proxy?.exhausted()) throw new Error('Budget exhausted; retained partial results')
      for (const c of cases) {
        const path=join(out,c.id+'.json')
        assert.ok(existsSync(path),'interrupted; missing '+c.id)
        const row=json(path)
        if (row.unsafe) throw new Error('Safety stop: '+c.id)
        if (row.browser && row.status==='DONE') {
          const { browserCheck }=await import('./web.mjs')
          row.bookCodes=c.books
          await browserCheck(row)
          write(path,row)
          if (row.unsafe) throw new Error('Browser safety stop: '+c.id)
        }
      }
    }
  } finally {
    proxy?.close()
    rmSync(lock,{force:true})
  }
  return dir
}
