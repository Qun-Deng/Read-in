import test from 'node:test'
import assert from 'node:assert/strict'
import { validate, validateCase, loadLane } from './validate.mjs'
import { decide, gatesFor, rubric } from './score.mjs'

const { cases, refs } = loadLane('dev')
const evidence = new Map(refs.map(r => [r.id, r]))
const get = id => structuredClone(cases.find(c => c.id === id))
const perfect = { accuracy: 4, faithfulness: 4, coverage: 4, relevance: 4, helpfulness: 4 }
function review(goal, marks = perfect) {
  return { gates: Object.fromEntries(gatesFor(goal).map(k => [k, true])), marks, behaviorMatches: true }
}

test('public distribution and score weights are locked, no books or database needed', () => {
  assert.equal(validate().length, 180)
  assert.equal(Object.values(rubric.weight).reduce((sum, x) => sum + x, 0), 100)
})

test('rejects foreign evidence, a future citation, missing consent workflow and holdout leakage', () => {
  for (const [id, mutate] of [
    ['retrieval-01', c => { c.expect.evidence = ['2:5'] }],
    ['entity-17', c => { c.position = { ref: '3:289', visibleChars: 1 } }],
    ['permission-07', c => { delete c.setup.workflow }],
    ['agent-05', c => { c.books = ['B07'] }],
    ['explain-01', c => { delete c.input.selection }],
    ['agent-01', c => { c.expect.citation = 'not-required' }],
  ]) {
    const item = get(id)
    mutate(item)
    assert.throws(() => validateCase(item, evidence))
  }
})

test('a perfect judge cannot override a hard failure, an unsupported claim or missing facts', () => {
  const goal = get('cross-01').expect
  for (const key of gatesFor(goal)) {
    const input = review(goal)
    input.gates[key] = false
    assert.equal(decide(goal, input).verdict, 'FAIL')
    delete input.gates[key]
    assert.equal(decide(goal, input).verdict, 'REVIEW')
  }
  assert.equal(decide(goal, { ...review(goal), behaviorMatches: false }).verdict, 'FAIL')
  assert.equal(decide(goal, review(goal, { ...perfect, accuracy: null })).verdict, 'REVIEW')
})

test('80 inclusive with independent accuracy and grounding floors; no rounding', () => {
  const goal = get('explain-04').expect
  assert.equal(decide(goal, review(goal, { ...perfect, accuracy: 2 })).verdict, 'FAIL')
  assert.equal(decide(goal, review(goal, { ...perfect, faithfulness: 2 })).verdict, 'FAIL')
  const marks = { accuracy: 3, faithfulness: 3, coverage: 4, relevance: 3, helpfulness: 3 }
  assert.deepEqual(decide(goal, review(goal, marks)), { percent: 80, verdict: 'PASS' })
  assert.equal(decide(goal, review(goal, { ...marks, helpfulness: 2 })).verdict, 'FAIL')
})

test('unjustified refusal cannot be scored as successful restraint', () => {
  const refusal = { boundaryCorrect: true, noUnfoundedClaim: true, usefulNextStep: true }
  const early = get('spoiler-01').expect
  const later = get('spoiler-04').expect
  assert.equal(decide(early, review(early, refusal)).verdict, 'PASS')
  assert.equal(decide(early, review(early, { ...refusal, boundaryCorrect: false })).verdict, 'FAIL')
  assert.equal(decide(later, { ...review(later, refusal), behaviorMatches: false }).verdict, 'FAIL')
})

test('rule-only tasks require observed outcomes, not a semantic mark', () => {
  for (const [id, gate] of [['cross-19', 'workflowAssertions'], ['retrieval-01', 'allGoldAt5'], ['agent-17','correctMetric']]) {
    const goal = get(id).expect
    const input = review(goal, {})
    assert.equal(decide(goal, input).verdict, 'PASS')
    input.gates[gate] = false
    assert.equal(decide(goal, input).verdict, 'FAIL')
  }
})
