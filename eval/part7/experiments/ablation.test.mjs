import test from 'node:test'
import assert from 'node:assert/strict'
import { aggregate, arms } from './ablation.mjs'

function observation(ranks, hit, recall, rr, complete) {
  return { ablation:Object.fromEntries(arms.map(arm=>[arm,{ranks,hit,recall,rr,complete}])) }
}

test('macro recall does not confuse partial evidence, top-five hits and full coverage', () => {
  const result=aggregate([
    observation([42,11],1,0.5,0.5,false),
    observation([],0,0,0,false),
    observation([11,12],1,1,1,true)
  ])
  for (const metric of Object.values(result)) {
    assert.deepEqual(metric,{n:3,hits:2,hit5:2/3,recall5:0.5,mrr5:0.5,complete:1})
  }
})

test('partial arms, duplicate hits and neighbour-expanded lists are rejected', () => {
  const row=observation([3],1,1,1,true)
  delete row.ablation.VECTOR
  assert.throws(()=>aggregate([row]))
  for (const ranks of [[3,3],[1,2,3,4,5,6]]) {
    assert.throws(()=>aggregate([observation(ranks,1,1,1,true)]))
  }
})
