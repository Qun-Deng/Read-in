import { createHash } from 'node:crypto'
import { existsSync, readFileSync, writeFileSync } from 'node:fs'
import { pathToFileURL } from 'node:url'

function load(path) {
  const data = readFileSync(path, 'utf8')
  const [header, ...rows] = data.trimEnd().split(/\r?\n/).map(line => JSON.parse(line))
  const hash = createHash('sha256').update(data).digest('hex')
  const reviewPath = path + '.review.json'
  let reviews = []
  if (existsSync(reviewPath)) {
    const saved = JSON.parse(readFileSync(reviewPath, 'utf8'))
    if (saved.hash !== hash) throw Error('Review belongs to another run: ' + reviewPath)
    reviews = saved.reviews
  } else if (header.mode === 'live' && rows.length === header.ids.length) {
    reviews = rows.map(r => ({
      id: r.id, question: r.question, scope: r.scope, selection: r.selection, answer: r.answer,
      citations: r.citations, actions: r.actions, expectedSources: r.expectedSources,
      expectedOutcome: r.expectedOutcome, expectedAction: r.expectedAction,
      checks: r.checks, violations: r.violations, success: null,
      citationsSupported: null, refusalCorrect: null, notes: '',
    }))
    writeFileSync(reviewPath, JSON.stringify({ hash, reviews }, null, 2) + '\n', { flag: 'wx' })
  }
  return { header, rows, reviews }
}

function validate(runs) {
  if (!runs.length) throw Error('Pass one or more agent evaluation JSONL files.')
  const first = runs[0].header
  const arms = new Set()
  for (const { header: h, rows, reviews } of runs) {
    if (h.version !== 1 || !['offline', 'live'].includes(h.mode) || !['A', 'B', 'C'].includes(h.arm)
      || !h.fingerprint || !h.main || !h.ids?.length || new Set(h.ids).size !== h.ids.length) {
      throw Error('Invalid evaluation manifest')
    }
    if (arms.has(h.arm)) throw Error('Duplicate arm: ' + h.arm)
    arms.add(h.arm)
    for (const key of ['mode', 'fingerprint', 'main', 'background', 'maxCalls', 'ids']) {
      if (JSON.stringify(h[key]) !== JSON.stringify(first[key])) throw Error('Incompatible runs: ' + key)
    }
    if (rows.some((r, i) => r.id !== h.ids[i]) || (runs.length > 1 && rows.length !== h.ids.length)) {
      throw Error('Incomplete or mismatched case set: ' + h.arm)
    }
    if (reviews.length && (reviews.length !== rows.length || reviews.some((r, i) =>
      r.id !== rows[i].id || ['success', 'citationsSupported', 'refusalCorrect'].some(k =>
        r[k] !== null && typeof r[k] !== 'boolean')))) throw Error('Invalid review for arm ' + h.arm)
  }
}

function quantiles(values) {
  const ms = values.filter(Number.isFinite).sort((a, b) => a - b)
  return ms.length ? [0.5, 0.95].map(q => ms[Math.ceil(ms.length * q) - 1]).join('/') : '—'
}

const ratio = (n, total) => total ? n + '/' + total : '—'
const count = (rows, fn) => rows.filter(fn).length
const dollars = n => '$' + n.toFixed(6)

function summarize({ header: h, rows, reviews }) {
  const live = h.mode === 'live'
  const all = rows.length === h.ids.length
  const reviewed = new Map(reviews.map(r => [r.id, r]))
  const events = rows.flatMap(r => r.events)
  const unknown = count(events, e => !Number.isFinite(e.usd))
  const cost = events.reduce((sum, e) => sum + (e.usd ?? 0), 0)
  const priced = all && !unknown && rows.every(r => r.accounted)
  const successes = rows.filter(r => {
    const review = reviewed.get(r.id)
    return r.completed && !r.violations.length && review?.success === true
      && review.citationsSupported !== false && review.refusalCorrect !== false
  })
  const scored = live && all && rows.every(r => !r.completed || r.violations.length || reviewed.get(r.id)?.success != null)
  const grade = key => {
    const applicable = reviews.filter(r => r[key] != null)
    return live ? ratio(count(applicable, r => r[key]), applicable.length) : '—'
  }
  const tokens = key => all && events.every(e => Number.isFinite(e[key])) && rows.every(r => r.accounted)
    ? events.reduce((n, e) => n + e[key], 0) : '未知'
  const metrics = [
    h.arm, ratio(count(rows, r => r.completed), h.ids.length),
    ratio(count(rows, r => r.context?.task === r.expectedTask), rows.length),
    count(rows, r => r.violations.length), count(rows, r => r.checks.length),
    scored ? ratio(successes.length, rows.length) : '—', grade('citationsSupported'), grade('refusalCorrect'),
    quantiles(rows.filter(r => r.completed).map(r => r.firstTextMs)),
    quantiles(rows.filter(r => r.completed).map(r => r.elapsedMs)),
    events.length, tokens('input') + '/' + tokens('output'),
    ratio(count(rows, r => r.retry), rows.length),
    ratio(count(rows, r => r.events.some(e => e.fallback)), rows.length),
    count(events, e => e.source === 'ESTIMATED'), unknown,
    live && priced ? dollars(cost) : '—',
    scored && priced && successes.length ? dollars(cost / successes.length) : '—',
  ]
  const problems = rows.filter(r => !r.completed || !r.accounted || r.violations.length || r.checks.length
    || reviewed.get(r.id)?.success != null && !successes.includes(r))
  const details = problems.map(r => '- ' + r.id + ': ' + [
    ...r.violations, ...r.checks, r.error, !r.accounted && 'usage-incomplete',
    reviewed.get(r.id)?.success != null && !successes.includes(r) && 'review-failed',
  ].filter(Boolean).join(', '))
  if (!all) details.push('- 未执行：' + h.ids.slice(rows.length).join(', '))
  const models = [...new Set(events.map(e => e.phase + ':' + e.provider + '/' + e.model))]
  // The outline tool waits for DIGEST; it is not an async title/memory job in this harness.
  const background = new Set(['TITLE', 'MEMORY', 'PROFILE', 'GRAPH', 'ECHO'])
  const digests = events.filter(e => e.phase === 'DIGEST')
  const subtotal = group => group.length + ' 次' + (live && priced
    ? '，' + dollars(group.reduce((n, e) => n + e.usd, 0)) : '')
  const lines = ['### ' + h.arm, '', '实际阶段与模型：' + (models.join('，') || '无'), '',
    '前台：' + subtotal(events.filter(e => !background.has(e.phase))) +
      '；后台：' + subtotal(events.filter(e => background.has(e.phase))) + '。', '',
    '前台中按需生成章节摘要（DIGEST）：' + subtotal(digests) + '。', '',
    '网关失败或取消：' + count(events, e => e.status !== 'SUCCESS') + '；用量未知：' +
      count(events, e => e.source === 'UNKNOWN') + '。', '',
    '| 题型 | 完成 | 任务成功 | 首字 ms P50/P95 | 工具次数 | 网关调用 |', '|---|---|---|---|---|---|']
  for (const category of new Set(rows.map(r => r.id.split('-')[0]))) {
    const group = rows.filter(r => r.id.startsWith(category + '-'))
    lines.push('| ' + [category, ratio(count(group, r => r.completed), group.length),
      scored ? ratio(count(group, r => successes.includes(r)), group.length) : '—',
      quantiles(group.filter(r => r.completed).map(r => r.firstTextMs)),
      group.reduce((n, r) => n + (r.context?.toolCalls ?? 0), 0),
      group.reduce((n, r) => n + r.events.length, 0)].join(' | ') + ' |')
  }
  return { metrics, lines: [...lines, '', ...details, ''], scored, successes: successes.map(r => r.id) }
}

export function report(runs) {
  validate(runs)
  const h = runs[0].header
  const results = runs.map(summarize)
  const lines = [
    '# 阅读 Agent 对照评测', '',
    h.mode === 'offline' ? '**离线冒烟：模拟传输，数字不代表模型质量、线上延迟或实际费用。**'
      : '**真模型 Chat，固定测试向量。未完成的人工评价不计作成功或失败。**',
    '', '主模型：' + h.main + '；后台标题与记忆：' + (h.background ? '开启' : '关闭') + '；批次指纹：' + h.fingerprint,
    '', '| 组 | 完成 | 路由命中 | 边界异常题 | 待核查题 | 任务成功 | 引用支持 | 正确拒答 | 首字 ms P50/P95 | 总耗时 ms P50/P95 | 网关调用 | 输入/输出 tok | 补查 | 降级 | 估算调用 | 费用未知调用 | 总费用 | 每成功任务费用 |',
    '|' + '---|'.repeat(18),
    ...results.map(r => '| ' + r.metrics.join(' | ') + ' |'), '',
    '费用按网关价格表估算，计入失败及关联后台调用。缺价、未完整归集、无成功任务时不推算单位成本。延迟仅统计完成题。', '',
  ]
  const baseline = results.find(r => r.metrics[0] === 'A')
  if (baseline?.scored) {
    for (const result of results.filter(r => r !== baseline && r.scored)) {
      const regressions = baseline.successes.filter(id => !result.successes.includes(id))
      lines.push('相对 A 回退的题目（' + result.metrics[0] + '）：' + (regressions.join(', ') || '无'), '')
    }
  }
  return [...lines, ...results.flatMap(r => r.lines)].join('\n')
}

if (process.argv[1] && import.meta.url === pathToFileURL(process.argv[1]).href) {
  const paths = process.argv.slice(2)
  const md = report(paths.map(load))
  writeFileSync(paths[0] + '.md', md)
  console.log(md)
}
