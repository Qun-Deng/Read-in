// Private runs and review packets stay outside the repository. Emit aggregates only.
import {execFileSync} from 'node:child_process'
import {fileURLToPath} from 'node:url'
import assert from 'node:assert/strict'

const run=(script,...args)=>JSON.parse(execFileSync(process.execPath,
  [fileURLToPath(new URL(script,import.meta.url)),...args],{encoding:'utf8'}))
const report=run('../part8/compare.mjs','--part11')
report.ablation=run('ablation.mjs')
report.compound=run('compound.mjs')
report.calibration=run('../part10/calibration.mjs','report','--part11')
assert.equal(report.ablation['multi-query'].recall,report.evidence.current.retrieval.recall)
assert.equal(report.regression.n,220)
assert.equal(report.total.n,300)
console.log(JSON.stringify(report,null,2))
