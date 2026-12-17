// Isolate the JDBC varchar -> vector conversion on the same rows and database session.
// No host port, volume or application credentials. Only the container created here is removed.
import {execFileSync} from 'node:child_process'
import {setTimeout as wait} from 'node:timers/promises'
import assert from 'node:assert/strict'

const docker=(args,input)=>execFileSync('docker',args,{encoding:'utf8',input,timeout:180000,maxBuffer:8_000_000}).trim()
const id=docker(['run','--rm','-d','--network','none','-e','POSTGRES_HOST_AUTH_METHOD=trust',
  'pgvector/pgvector:pg17'])
assert.match(id,/^[a-f0-9]{64}$/)
try {
  for(let i=0;i<90;i++) {
    try {
      docker(['exec',id,'pg_isready','-U','postgres','-h','127.0.0.1'])
      break
    } catch (error) {
      if (i===89) throw error
      await wait(500)
    }
  }
  const sql=String.raw
  const rows=docker(['exec','-i',id,'psql','-U','postgres','-X','-qAt','-v','ON_ERROR_STOP=1'],sql`
    CREATE EXTENSION IF NOT EXISTS vector;
    SET plan_cache_mode=force_generic_plan;
    SET max_parallel_workers_per_gather=0;
    DO $$ BEGIN PERFORM setseed(0.414); END $$;
    CREATE TEMP TABLE samples AS SELECT i, array(SELECT (random()+0*i)::real FROM generate_series(1,1536))::vector(1536) AS v
    FROM generate_series(1,2200) i;
    ANALYZE samples;
    PREPARE original(varchar) AS SELECT array_agg(i) FROM (SELECT i FROM samples WHERE i<=2000 ORDER BY v <=> $1::vector,i LIMIT 5) q;
    PREPARE revised(varchar) AS SELECT array_agg(i) FROM (SELECT i FROM samples WHERE i<=2000 ORDER BY v <=> (SELECT $1::vector),i LIMIT 5) q;
    CREATE FUNCTION pg_temp.observe(arm text, q varchar) RETURNS jsonb LANGUAGE plpgsql AS $$
    DECLARE p json; hits int[];
    BEGIN
        EXECUTE format('EXPLAIN (ANALYZE,BUFFERS,FORMAT JSON) EXECUTE %I(%L)',arm,q) INTO p;
        EXECUTE format('EXECUTE %I(%L)',arm,q) INTO hits;
        RETURN jsonb_build_object('arm',arm,'ms',p->0->'Execution Time','init',p::text like '%InitPlan%','ids',hits);
    END $$;
    SELECT json_build_array(pg_temp.observe(CASE WHEN i%2=0 THEN 'original' ELSE 'revised' END,v::varchar),
                            pg_temp.observe(CASE WHEN i%2=0 THEN 'revised' ELSE 'original' END,v::varchar))
    FROM samples WHERE i>2000 ORDER BY i LIMIT 22;
  `).split(/\r?\n/).map(JSON.parse)
  assert.equal(rows.length,22)
  const samples=rows.slice(2)
  for(const [a,b] of samples) {
    assert.equal(a.ids.length,5)
    assert.deepEqual(a.ids,b.ids)
  }
  const stats=arm=>{
    const group=samples.flat().filter(s=>s.arm===arm)
    const ms=group.map(s=>s.ms).sort((a,b)=>a-b)
    return {p50:ms[9],p95:ms[18],initPlans:group.filter(s=>s.init).length}
  }
  console.log(JSON.stringify({rows:2000,dimension:1536,matchedTop5:samples.length,
    original:stats('original'),revised:stats('revised')},null,2))
} finally {
  docker(['rm','-f',id])
}
