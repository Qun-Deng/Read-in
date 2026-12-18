import http from 'k6/http'
import {Counter} from 'k6/metrics'

// The opt-in launcher injects only ephemeral, synthetic accounts via standard input.
const fixture = __FIXTURE__
const done = new Counter('completed')
const conflict = new Counter('conflict')
const invalid = new Counter('invalid')
const rejected = new Counter('rejected')
const timedOut = new Counter('timed_out')
export const options = {
  scenarios: {load:{executor:'per-vu-iterations',vus:fixture.vus,iterations:fixture.iterations,maxDuration:'120s'}},
  summaryTrendStats: ['med','p(95)','p(99)','max']
}
export default function () {
  const user = fixture.users[fixture.duplicate ? 0 : __VU-1]
  const suffix = fixture.duplicate ? 0 : __VU*1000+__ITER
  const requestId = fixture.prefix + String(suffix).padStart(12,'0')
  const res=http.post(fixture.url,JSON.stringify({
    requestId,question:'请解释这段话',intentHint:'EXPLAIN_SELECTION',
    scope:{level:'SELECTION',bookId:user.book,spineIndex:1,maxChunkIndex:0,
      selection:{quote:fixture.quote},pageAnchorExcerpt:fixture.quote}
  }),{headers:{'Content-Type':'application/json',Authorization:'Bearer '+user.jwt},timeout:'40s'})
  const text=res.body||''
  const ok=res.status===200 && (text.match(/event:done/g)||[]).length===1 &&
    !text.includes('event:error') && text.includes('load-end') && text.includes(requestId)
  const busy=fixture.duplicate && text.includes('event:error') && text.includes('"code":409')
  done.add(ok?1:0)
  conflict.add(busy?1:0)
  invalid.add(!ok&&!busy?1:0)
  rejected.add(res.status===429 || text.includes('"code":429') ? 1 : 0)
  timedOut.add(res.error_code===1050 || res.status===504 || text.includes('"code":504') ? 1 : 0)
}
export function handleSummary(data) {
  const m=data.metrics,elapsed=data.state.testRunDurationMs
  return {stdout:'P14 '+JSON.stringify({vus:fixture.vus,duplicate:fixture.duplicate,requests:m.http_reqs.values.count,
    done:m.completed.values.count,conflicts:m.conflict.values.count,invalid:m.invalid.values.count,
    rejected:m.rejected.values.count,timedOut:m.timed_out.values.count,
    durationMs:elapsed,completedPerSecond:m.completed.values.count*1000/elapsed,
    httpMs:m.http_req_duration.values})+'\n'}
}
