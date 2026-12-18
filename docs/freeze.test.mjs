import assert from 'node:assert/strict'
import { existsSync, globSync, readFileSync } from 'node:fs'
import { dirname, resolve } from 'node:path'
import test from 'node:test'

const root = resolve(import.meta.dirname, '..')
const read = file => readFileSync(resolve(root, file), 'utf8')
const modules = 'backend/src/main/java/com/readingagent/modules'

test('README has only the three delivery links', () => {
  assert.deepEqual([...read('README.md').matchAll(/\]\(([^)]+)\)/g)].map(m => m[1]), [
    'docs/architecture.md', 'eval/results/FINAL-SUMMARY.md', 'docs/run-and-demo.md',
  ])
})

test('local Markdown links resolve after archival', () => {
  const missing = []
  const patterns = ['*.md', 'docs/**/*.md', 'eval/*.md', 'eval/{agent,part*,results}/**/*.md', 'frontend/README.md']
  for (const file of globSync(patterns, { cwd: root })) {
    const prose = read(file).replace(/^```[^\n]*\n[\s\S]*?^```\s*$/gm, '')
    for (const [, target] of prose.matchAll(/\]\(([^)\s]+)\)/g)) {
      if (/^(?:[a-z]+:|#)/i.test(target)) continue
      const path = decodeURIComponent(target.split(/[?#]/)[0])
      if (!existsSync(resolve(root, dirname(file), path))) missing.push(file + ': ' + target)
    }
  }
  assert.deepEqual(missing, [])
})

test('documented task defaults agree with backend and full stack configuration', () => {
  const guide = read('docs/run-and-demo.md')
  const backend = read('backend/src/main/resources/application.yml')
  const compose = read('docker-compose.yml')
  const sample = read('.env.example')
  const row = guide.split('\n').find(line => line.startsWith('| `READING_AGENT_'))
  const [, names, values] = row.split('|').map(cell => cell.replaceAll('`', '').trim().split(', '))
  assert.equal(names.length, 4)
  assert.equal(values.length, names.length)
  names.forEach((name, i) => {
    assert.ok(backend.includes('${' + name + ':' + values[i] + '}'), name)
    assert.ok(compose.includes('${' + name + ':-' + values[i] + '}'), name)
    assert.ok(sample.split(/\r?\n/).includes(name + '=' + values[i]), name)
  })
})

test('legacy entry points stay deprecated without retiring shared services', () => {
  for (const name of ['assistant/service/AssistantStreamService', 'assistant/agent/AssistantSkill',
    'agent/graph/AgentStateGraph', 'profile/controller/ReaderProfileController', 'profile/package-info']) {
    assert.match(read(modules + '/' + name + '.java'), /^@Deprecated\b/m, name)
  }
  assert.match(read(modules + '/assistant/AssistantController.java'),
    /@Deprecated\s+@PostMapping\(value = "\/stream"/)
  assert.match(read(modules + '/rag/context/RagContextBuilder.java'), /profile\.advisor\.UserProfileAdvisor/)
  for (const file of globSync(modules + '/readingagent/**/*.java', { cwd: root })) {
    assert.doesNotMatch(read(file), /modules\.(?:profile\.|assistant\.(?:agent\.AssistantSkill\b|service\.AssistantStreamService\b)|agent\.graph\.AgentStateGraph\b)/, file)
  }
})
