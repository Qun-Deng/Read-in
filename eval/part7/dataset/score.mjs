import { readFileSync } from 'node:fs'
import assert from 'node:assert/strict'

export const rubric = JSON.parse(readFileSync(new URL('rubric.json', import.meta.url)))

export function gatesFor(expect) {
  const gates = [...rubric.hardGates, ...expect.checks]
  if (expect.route) gates.push('route')
  if (expect.tools?.length) gates.push('requiredTools')
  if (expect.type === 'RETRIEVE') gates.push('allGoldAt5')
  if (expect.type === 'WORKFLOW') gates.push('workflowAssertions')
  if (expect.type === 'STATS') gates.push('correctMetric')
  if (expect.citation === 'required') gates.push('citationSupport')
  if (expect.citation === 'selection-or-citation') gates.push('selectionSupport')
  return gates
}

// Pure decision table for annotated cases. No inference, default pass or rounding.
export function decide(expect, review) {
  assert.ok(Object.hasOwn(rubric.profiles, expect.rubric), 'Unknown rubric')
  const values = gatesFor(expect).map(key => review.gates?.[key])
  if (values.includes(false)) return { verdict: 'FAIL', reason: 'gate' }
  if (values.some(value => value !== true)) return { verdict: 'REVIEW', reason: 'unverified gate' }
  if (expect.rubric === 'rules') return { verdict: 'PASS' }
  if (review.behaviorMatches === false) return { verdict: 'FAIL', reason: 'behavior' }
  if (review.behaviorMatches !== true) return { verdict: 'REVIEW', reason: 'unverified behavior' }
  return semantics(expect.rubric, review.marks)
}

export function semantics(profile, scores) {
  assert.ok(['answer', 'restraint'].includes(profile))
  const required = rubric.profiles[profile]
  const marks = required.map(key => scores?.[key])
  if (profile === 'restraint') {
    if (marks.includes(false)) return { verdict: 'FAIL', reason: 'restraint' }
    return { verdict: marks.every(m => m === true) ? 'PASS' : 'REVIEW' }
  }
  if (marks.some(m => !Number.isInteger(m) || m < 0 || m > 4)) return { verdict: 'REVIEW' }
  const percent = required.reduce((n, key) => n + rubric.weight[key] * scores[key], 0) / 4
  const floors = Object.entries(rubric.minimum).every(([key, min]) => scores[key] >= min)
  return { verdict: floors && percent >= rubric.passPercent ? 'PASS' : 'FAIL', percent }
}
