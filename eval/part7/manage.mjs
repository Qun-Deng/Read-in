import assert from 'node:assert/strict'
import { spawnSync } from 'node:child_process'
import { randomBytes } from 'node:crypto'
import { existsSync, mkdirSync, readFileSync, writeFileSync, rmSync } from 'node:fs'
import { join, resolve } from 'node:path'
import { fileURLToPath } from 'node:url'
import { home, manifest, prepare, readers, sha, verify } from './corpus.mjs'

const [action, mode = 'dev', confirmation] = process.argv.slice(2)
if (action === 'prepare') {
  await prepare(process.argv[3] && resolve(process.argv[3]))
  process.exit(0)
}
assert.ok(['dev', 'full'].includes(mode), 'Choose dev or full')
assert.ok(['init', 'verify', 'snapshot', 'restore', 'stop', 'clean'].includes(action),
  'Expected prepare, init, verify, snapshot, restore, stop or clean')
if (['restore', 'clean', 'snapshot'].includes(action)) {
  assert.equal(confirmation, '--confirm-' + mode, 'This operation replaces or removes evaluation data')
}

const root = fileURLToPath(new URL('../../', import.meta.url))
const dir = join(home, mode)
const access = join(dir, 'access.json')
const s3File = join(dir, 's3.json')
const db = 'readin_eval_' + mode
const secret = () => randomBytes(20).toString('hex')
const privateJson = (file, data) => writeFileSync(file, JSON.stringify(data, null, 2), { mode: 0o600, flag: 'wx' })

if (action === 'init' && !existsSync(access)) {
  mkdirSync(dir, { recursive: true, mode: 0o700 })
  privateJson(access, {
    db: secret(), s3: secret(),
    users: Object.fromEntries(Object.keys(readers).map(user => [user, randomBytes(16).toString('hex')])),
  })
}
const credentials = JSON.parse(readFileSync(access))
if (!existsSync(s3File)) {
  privateJson(s3File, { identities: [{
    name: db, credentials: [{ accessKey: db, secretKey: credentials.s3 }],
    actions: ['Admin', 'Read', 'Write', 'List', 'Tagging'],
  }] })
}

const env = {
  ...process.env,
  COMPOSE_DISABLE_ENV_FILE: '1',
  EVAL_DB: db, EVAL_DB_PASSWORD: credentials.db, EVAL_S3_FILE: s3File,
  EVAL_DB_PORT: mode === 'dev' ? '15437' : '15438',
  EVAL_S3_PORT: mode === 'dev' ? '18337' : '18338',
  READIN_EVAL_HOME: home, READIN_EVAL_MODE: mode,
}
function run(program, args, options = {}) {
  const child = spawnSync(program, args, { cwd: root, stdio: 'inherit', env, ...options })
  if (child.error) throw child.error
  if (child.status !== 0) throw new Error(program + ' failed: ' + child.status)
}
const compose = (...args) => run('docker', ['compose',
  '-f', 'eval/part7/compose.yml', '-p', 'readin-eval-' + mode, ...args])
const pg = (...args) => compose('exec', '-T', '-u', 'postgres', 'postgres', ...args)
const dump = '/var/lib/postgresql/data/part7.dump'
function snapshot() {
  pg('pg_dump', '-U', 'eval_owner', '-d', db, '-Fc', '-f', dump + '.tmp')
  pg('pg_restore', '-f', '/dev/null', dump + '.tmp')
  pg('mv', dump + '.tmp', dump)
}

if (action === 'clean' || action === 'stop') {
  compose('down', ...(action === 'clean' ? ['--volumes'] : []))
  if (action === 'clean') {
    rmSync(s3File)
    rmSync(access)
  }
} else {
  for (const book of manifest.books) {
    if (book.split === 'holdout' && mode === 'dev') continue
    verify(book, readFileSync(join(home, book.id + '.epub')))
    assert.equal(sha(readFileSync(join(home, book.id + '.json'))), book.mapSha256, book.id + ': mapping mismatch')
  }
  compose('up', '-d', '--wait', '--pull', 'never')
  if (action === 'restore') {
    pg('pg_restore', '-U', 'eval_owner', '-d', db, '--single-transaction', '--clean', '--if-exists', dump)
  }
  const windows = process.platform === 'win32'
  run(windows ? 'cmd.exe' : './mvnw', [
    ...(windows ? ['/d', '/c', 'mvnw.cmd'] : []),
    '-o', '-q', '-Dtest=Part7FixtureIT', '-Dpart7.action=' + action, 'test',
  ], { cwd: join(root, 'backend') })
  if (action === 'snapshot' || action === 'init') snapshot()
  console.log(mode, action, 'OK. Local account file:', access)
}
