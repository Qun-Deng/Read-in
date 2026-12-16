import { parseArgs } from 'node:util'
import { join } from 'node:path'
import { existsSync } from 'node:fs'
import assert from 'node:assert/strict'
import { run } from './launch.mjs'
import { runs, safeName } from './plan.mjs'
import { report } from './report.mjs'
import { exportReviews, human, judge, importScreens } from './judge.mjs'

const flags=['live','resume','retry-failed','bge','ablate']
const strings=['ids','phase','arms','feature','family','limit','max-calls','usd','tokens','stream-tokens','input-rate','output-rate','unlock-holdout','file']
const { values, positionals }=parseArgs({allowPositionals:true, options:Object.fromEntries([
  ...strings.map(k=>[k,{type:'string'}]),...flags.map(k=>[k,{type:'boolean'}])
])})
assert.equal(positionals.length,2,'usage: node eval/part7/runner/cli.mjs run|report|export|judge|review NAME [options]')
const [action, name]=positionals
const dir=join(runs,safeName(name))
if (action==='run') {
  assert.ok(!values.ablate || (values.bge && values.family==='retrieval' && !values.live),
    'ablation requires --bge --family retrieval without --live')
  assert.ok(!(values.resume && values['retry-failed']),'choose resume or retry-failed')
  try { await run(name,values) }
  finally { if (existsSync(join(dir,'config.json')) && !existsSync(join(dir,'running'))) report(dir) }
} else {
  assert.ok(!existsSync(join(dir,'running')), 'run still active')
  if (action==='export') exportReviews(dir)
  else if (action==='screen') {
    importScreens(dir,values.file)
    report(dir)
  }
  else if (action==='review') human(dir,values.file)
  else if (action==='judge') {
    assert.ok(values.live,'judge requires --live with a separate budget')
    await judge(dir,values)
    report(dir)
  } else if (action==='report') report(dir)
  else throw new Error('unknown command')
}
console.log('Private run directory:', dir)
