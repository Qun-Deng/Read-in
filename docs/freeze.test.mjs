import assert from 'node:assert/strict'
import { execFileSync } from 'node:child_process'
import { existsSync, globSync, readFileSync } from 'node:fs'
import { dirname, resolve } from 'node:path'
import test from 'node:test'

const root = resolve(import.meta.dirname, '..')
const read = file => readFileSync(resolve(root, file), 'utf8')
const modules = 'backend/src/main/java/com/readingagent/modules'

test('README is the only tracked Markdown document and links to the demo', () => {
  const tracked = execFileSync('git', ['ls-files', '-z'], { cwd: root, encoding: 'utf8' }).split('\0')
  assert.deepEqual(tracked.filter(path => /\.(md|markdown|mdx)$/i.test(path)), ['README.md'])
  const prose = read('README.md').replace(/^```[^\n]*\n[\s\S]*?^```\s*$/gm, '')
  const links = [...prose.matchAll(/\]\(([^)\s]+)\)/g)].map(m => m[1])
  assert.ok(links.includes('docs/media/Read-in-demo.mp4?raw=1'))
  for (const target of links) {
    if (/^(?:[a-z]+:|#)/i.test(target)) continue
    const path = decodeURIComponent(target.split(/[?#]/)[0])
    assert.ok(existsSync(resolve(root, path)), path)
  }
})

test('documented task defaults agree with backend and full stack configuration', () => {
  const guide = read('README.md')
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
