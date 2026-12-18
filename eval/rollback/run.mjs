// Offline: Node 24, JDK 21, Git and already cached dependency jars. No app bootstrap.
import { execFileSync, spawn } from 'node:child_process';
import { createHash } from 'node:crypto';
import { copyFileSync, mkdtempSync, rmSync, writeFileSync } from 'node:fs';
import { homedir, tmpdir } from 'node:os';
import { delimiter, join, resolve } from 'node:path';
import { createInterface } from 'node:readline';
import { DatabaseSync } from 'node:sqlite';
import assert from 'node:assert/strict';

const root = resolve(import.meta.dirname, '../..');
const work = mkdtempSync(join(tmpdir(), 'store-rollback-'));
const db = new DatabaseSync(':memory:');
const jars = [
  ...['jdbc', 'tx', 'beans', 'context', 'core', 'jcl'].map(n =>
    `org/springframework/spring-${n}/6.2.19/spring-${n}-6.2.19.jar`),
  ...['core', 'databind', 'annotations'].map(n => {
    const v = n === 'annotations' ? '2.21' : '2.21.4';
    return `com/fasterxml/jackson/core/jackson-${n}/${v}/jackson-${n}-${v}.jar`;
  }),
  'jakarta/validation/jakarta.validation-api/3.0.2/jakarta.validation-api-3.0.2.jar'
].map(jar => join(homedir(), '.m2/repository', jar));
const sources = [
  'common/exception/BusinessException', 'modules/note/model/NoteColor',
  'modules/assistant/model/EvidenceItem', 'modules/assistant/model/HistoryMessage',
  'modules/assistant/model/vo/AssistantCitationVO', 'modules/readingagent/service/AgentConversationStore',
  ...['AgentActionProposal', 'ComparisonClarification', 'ConfirmAgentProposalResponseVO',
    'ReadingAgentRequest', 'ReadingLink', 'ReadingAgentResponseVO', 'ResolvedScope', 'ScopeLevel',
    'SelectionAnchor', 'GraphAnchor', 'ReadingScope'].map(n => 'modules/readingagent/model/' + n)
].map(n => 'backend/src/main/java/com/readingagent/' + n + '.java');

function compile(version) {
  const cwd = mkdtempSync(join(work, version));
  const git = (...args) => execFileSync('git', ['-C', root, ...args], {cwd});
  const files = sources.map(path => {
    const name = path.split('/').at(-1);
    if (version === 'old') writeFileSync(join(cwd, name), git('show', 'ca37195:' + path), {flag: 'wx'});
    else copyFileSync(join(root, path), join(cwd, name));
    return name;
  });
  copyFileSync(join(import.meta.dirname, 'Probe.java'), join(cwd, 'Probe.java'));
  console.log(version, git('hash-object', '--no-filters', join(cwd, 'AgentConversationStore.java')).toString().trim());
  execFileSync('javac', ['-encoding', 'UTF-8', '-proc:none', '-cp', jars.join(delimiter),
    '-d', '.', ...files, 'Probe.java'], {cwd, stdio: 'inherit'});
  return cwd;
}

function setup() {
  db.function('sha256', s => createHash('sha256').update(s, 'utf8').digest('hex'));
  db.function('clock_timestamp', () => Math.floor(Date.now() / 1000));
  db.function('now', () => Math.floor(Date.now() / 1000));
  db.exec(`
    CREATE TABLE chat_sessions(id INTEGER PRIMARY KEY, user_id, book_id, scope, updated_at, reading_link_closed DEFAULT 0);
    CREATE TABLE chat_messages(id INTEGER PRIMARY KEY, session_id, user_id, request_id, role, content, status,
      scope_level, spoiler_guard, selection_quote, max_chunk_index, agent_visible_chars, agent_request_hash,
      reading_link, agent_owner, agent_lease_until, agent_cancel_requested DEFAULT 0, error_message, updated_at,
      created_at DEFAULT 1, actions, agent_usage, agent_clarification, agent_action_receipts,
      UNIQUE(user_id,request_id,role));
    CREATE TABLE chat_message_citations(id INTEGER PRIMARY KEY, message_id, user_id, chunk_id, note_id,
      reflection_id, citation_label, agent_excerpt);
    CREATE TABLE books(id, user_id, title);
    CREATE TABLE book_chunks(id, user_id, book_id, chunk_index, created_at, anchor_json, chapter_title, content);
    CREATE TABLE reading_notes(id, user_id, book_id, chapter_title, quote, content, cfi);
    CREATE TABLE reading_reflections(id, user_id, book_id, chapter_title, content, spine_index);
    INSERT INTO books VALUES (101,101,'Book'),(202,202,'Book');
    INSERT INTO book_chunks SELECT id,user_id,id,7,0,'{"spineIndex":1}','Chapter','full' FROM books;
  `);
}

function execute([sql, args]) {
  // Sequential only: no PostgreSQL advisory locking or transaction simulation.
  if (sql.startsWith('SELECT pg_try_advisory_xact_lock(')) return [{claimed: true}];
  const stmt = db.prepare(sql.replaceAll("convert_to(?, 'UTF8')", '?')
    .replaceAll('::text', '').replaceAll('CAST(? AS jsonb)', '?')
    .replaceAll("interval '60 seconds'", '60').replace('left(?, 500)', 'substr(?, 1, 500)')
    .replaceAll("E'\\n'", 'char(10)'));
  const values = args.map(v => typeof v === 'boolean' ? Number(v) : v);
  return stmt.columns().length ? stmt.all(...values) : stmt.run(...values).changes;
}

async function probe(cwd, ...args) {
  const child = spawn('java', ['-Dfile.encoding=UTF-8', '-cp', ['.', ...jars].join(delimiter),
    'Probe', ...args.map(String)], {cwd, stdio: ['pipe', 'pipe', 'inherit']});
  const done = new Promise((res, rej) => child.once('error', rej).once('close', res));
  let code;
  try {
    for await (const line of createInterface({input: child.stdout})) {
      child.stdin.write(JSON.stringify(execute(JSON.parse(line))) + '\n');
    }
  } finally {
    child.stdin.end();
    code = await done;
  }
  assert.equal(code, 0, 'Probe failed: ' + args.join(' '));
}

try {
  const dirs = {old: compile('old'), current: compile('current')};
  setup();
  await probe(dirs.old, 'seed', 101);
  await probe(dirs.current, 'seed', 202);
  const receipt = JSON.stringify({0: {type: 'DRAFT_REFLECTION', resourceId: 9001, message: 'saved'}});
  assert.equal(db.prepare("UPDATE chat_messages SET agent_action_receipts=? WHERE user_id=202 AND role='ASSISTANT' AND status='COMPLETED'").run(receipt).changes, 1);
  const changes = () => db.prepare('SELECT total_changes() AS n').get().n;
  const baseline = changes();
  for (const [version, user] of [['current', 101], ['old', 202], ['current', 202], ['old', 101]]) {
    const row = db.prepare(`SELECT a.session_id AS sid, q.id AS qid, a.id AS aid FROM chat_messages a
      JOIN chat_messages q USING(session_id,user_id,request_id) WHERE a.role='ASSISTANT'
      AND q.role='USER' AND a.status='COMPLETED' AND a.user_id=?`).get(user);
    await probe(dirs[version], version, user, row.sid, row.qid, row.aid, user === 202 ? receipt : '{}');
    assert.equal(changes(), baseline);
    console.log('PASS reader=%s user=%d ids=%s changes=0 rewind=%s', version, user,
      JSON.stringify(row), version === 'old' ? 'UNSAFE_REPLAY' : '409');
  }
} finally {
  db.close();
  rmSync(work, {recursive: true});
}
