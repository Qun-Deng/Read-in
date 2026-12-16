import {test} from 'node:test'
import assert from 'node:assert/strict'
import {agreement,select} from './calibration.mjs'

test('only paired human and judge decisions count, with undefined rates preserved',()=>{
  const missing=agreement([{human:null,judge:'PASS'},{human:'FAIL',judge:'REVIEW'}])
  assert.equal(missing.paired,0)
  assert.equal(missing.kappa,null)
  assert.equal(missing.falsePassRate,null)
  const result=agreement([{human:'FAIL',judge:'PASS'},{human:'PASS',judge:'PASS'}])
  assert.equal(result.agreement,.5)
  assert.equal(result.falsePassRate,1)
  assert.equal(result.falseFailRate,0)
  assert.equal(result.kappa,0)
})

test('calibration selection balances task families and ignores input order',()=>{
  const rows=['a-01','a-02','b-01','c-01'].map((id,i)=>({test:{id},sampleHash:String(i)}))
  assert.deepEqual(select(rows,3),select(rows.reverse(),3))
  assert.equal(new Set(select(rows,3).map(e=>e.test.id[0])).size,3)
  assert.throws(()=>select(rows,5))
})
